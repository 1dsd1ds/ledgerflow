package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class Publication {
    private final JdbcTemplate db;
    private final String node;
    Publication(JdbcTemplate db,@Value("${ledger.node}") String node){
        this.db=db;
        this.node=node;
    }
    record Run(String merchant,int rev){}

    // 与分片处理独立轮询，最后一片提交后宕机也能继续发布。
    void finish(){
        var runs=db.query("""
            select s.merchant,s.rev from scope_state s where s.queued=1
              and exists (select 1 from recon_part p where p.merchant=s.merchant and p.rev=s.rev)
              and not exists (select 1 from recon_part p where p.merchant=s.merchant and p.rev=s.rev and p.phase<>'DONE')
            order by s.merchant limit 1 for update skip locked
            """,(rs,n)->new Run(rs.getString(1),rs.getInt(2)));
        runs.forEach(this::publish);
    }

    private void publish(Run run){
        var id=run.merchant();
        int rev=run.rev();
        db.update("""
            insert into ticket(merchant,txn,category,state,version)
            select merchant,txn,category,state,version from recon_delta where merchant=? and rev=?
            on duplicate key update category=values(category),state=values(state),version=values(version)
            """,id,rev);
        db.update("""
            insert into audit_event(merchant,txn,version,rev,state,actor,note)
            select merchant,txn,version,rev,state,?,case when state='RESOLVED' then '补单后两侧匹配' else '对账发现差异' end
            from recon_delta where merchant=? and rev=?
            """,node,id,rev);
        db.update("""
            insert into event_outbox(event_id,merchant,rev,txn,version,state)
            select concat(merchant,':',txn,':',version),merchant,rev,txn,version,state
            from recon_delta where merchant=? and rev=?
            """,id,rev);
        db.update("""
            insert into recon_run(merchant,rev,worker,total,diffs,duplicates,elapsed_ms)
            select merchant,rev,?,sum(total),sum(diffs),sum(duplicates),? - min(started_ms)
            from recon_part where merchant=? and rev=? group by merchant,rev
            """,node,System.currentTimeMillis(),id,rev);
        db.update("delete from recon_delta where merchant=? and rev=?",id,rev);
        db.update("update scope_state set completed=?,queued=0,failed=0 where merchant=?",rev,id);
    }
}
