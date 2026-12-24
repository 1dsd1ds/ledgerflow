package cn.ledgerflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
class Queries {
    private final Ledger ledger;
    private final JdbcTemplate db;
    private final SummaryCache cache;
    private final Outbox outbox;
    Queries(Ledger ledger,JdbcTemplate db,SummaryCache cache,Outbox outbox){
        this.ledger=ledger;this.db=db;this.cache=cache;this.outbox=outbox;
    }

    record Run(int rev,String worker,int total,int diffs,int duplicates,long elapsed,String time){}
    record Batch(int rev,String kind,int rows,String time){}
    record Count(String category,int count){}
    record Progress(int parts,int done,int failures,List<String> workers){}
    record Board(int rev,int completed,boolean queued,boolean failed,int total,int diffs,int duplicates,
                 List<Run> history,List<Batch> batches,List<Count> counts,Progress progress,Outbox.Stats events){}
    Board board(String id){
        var s=ledger.scope(id,false);
        var runs=db.query("select * from recon_run where merchant=? order by rev desc limit 50",
                (rs,n)->new Run(rs.getInt("rev"),rs.getString("worker"),rs.getInt("total"),
                    rs.getInt("diffs"),rs.getInt("duplicates"),rs.getLong("elapsed_ms"),rs.getString("created_at")),id);
        var batches=db.query("select * from imports where merchant=? order by rev desc limit 50",
                (rs,n)->new Batch(rs.getInt("rev"),rs.getString("source_kind"),rs.getInt("row_count"),rs.getString("created_at")),id);
        var counts=cache.load(id,s.completed(),()->db.query(
                "select category,count(*) from result_line where merchant=? and rev=? group by category",
                (rs,n)->new Count(rs.getString(1),rs.getInt(2)),id,s.completed()));
        var nodes=db.queryForList("select distinct worker from recon_part where merchant=? and rev=? and worker is not null order by worker",
                String.class,id,s.rev());
        var progress=db.queryForObject("""
            select count(*),sum(case when phase='DONE' then 1 else 0 end),sum(case when phase='FAILED' then 1 else 0 end)
            from recon_part where merchant=? and rev=?
            """,(rs,n)->new Progress(rs.getInt(1),rs.getInt(2),rs.getInt(3),nodes),id,s.rev());
        Run latest=runs.isEmpty()?new Run(0,"",0,0,0,0,""):runs.getFirst();
        return new Board(s.rev(),s.completed(),s.queued(),s.failed(),latest.total(),latest.diffs(),latest.duplicates(),
                runs,batches,counts,progress,outbox.stats(id));
    }
    record Item(String txn,String category,String type,Long local,Long channel,int copies,String state,int version){}
    record Page(List<Item> rows,long total,int rev){}
    record Evidence(String kind,String reference,String type,long amount,String outcome,int rev){}
    record Event(String state,String actor,String note,int rev,String time){}
    record Detail(Item item,List<Evidence> evidence,List<Event> events){}
    private static final String FROM_SQL="""
        from result_line r left join ticket t on r.merchant=t.merchant and r.txn=t.txn
        where r.merchant=? and r.rev=?
        """;
    private static final String FIELDS="select r.*,t.state,t.version ";
    private static final Set<String> CATEGORIES=Set.of("MATCH","AMOUNT_DIFF","STATUS_DIFF","LOCAL_ONLY","CHANNEL_ONLY","CHANNEL_CONFLICT","TYPE_DIFF");
    private Item item(ResultSet rs,boolean current) throws SQLException {
        String state=current?rs.getString("state"):rs.getString("ticket_state");
        return new Item(rs.getString("txn"),rs.getString("category"),rs.getString("flow_type"),
                rs.getObject("local_amount",Long.class),rs.getObject("channel_amount",Long.class),rs.getInt("copies"),
                state==null?"NONE":state,current?rs.getInt("version"):0);
    }
    private int revision(String id,int rev,int current){
        if(rev==0) return current;
        if(rev<1 || rev>current || db.queryForObject("select count(*) from recon_run where merchant=? and rev=?",Integer.class,id,rev)==0)
            throw new Fault(404,"对账批次不存在");
        return rev;
    }
    Page search(String id,int rev,String filter,String q,int page){
        if(page<1 || page>1000000 || !q.matches("[A-Z0-9_-]{0,48}")) throw new IllegalArgumentException("页码或交易号无效");
        int last=ledger.scope(id,false).completed();
        int selected=revision(id,rev,last);
        String state=selected==last?"t.state":"r.ticket_state";
        String where=switch(filter) {
            case "ALL" -> "";
            case "DIFF" -> " and r.category <> 'MATCH'";
            case "OPEN","RESOLVED","REVIEWED" -> " and "+state+"=?";
            default -> {
                if(!CATEGORIES.contains(filter)) throw new IllegalArgumentException("未知筛选条件");
                yield " and r.category=?";
            }
        };
        String clause=FROM_SQL+" and locate(?,r.txn)>0"+where;
        boolean param=where.endsWith("?");
        Object[] args=param?new Object[]{id,selected,q,filter}:new Object[]{id,selected,q};
        Object[] paged=param?new Object[]{id,selected,q,filter,(page-1)*10}:new Object[]{id,selected,q,(page-1)*10};
        var rows=db.query(FIELDS+clause+" order by r.txn limit 10 offset ?",(rs,n)->item(rs,selected==last),paged);
        return new Page(rows,db.queryForObject("select count(*) "+clause,Long.class,args),selected);
    }
    Detail detail(String id,String txn,int rev){
        int last=ledger.scope(id,false).completed();
        int selected=revision(id,rev,last);
        var rows=db.query(FIELDS+FROM_SQL+" and r.txn=?",(rs,n)->item(rs,last==selected),id,selected,txn);
        if(rows.isEmpty()) throw new Fault(404,"未找到此交易");
        var evidence=db.query("select * from evidence where merchant=? and txn=? and rev<=? order by rev,source_id",
            (rs,n)->new Evidence(rs.getString("source_kind"),rs.getString("ref_id"),rs.getString("flow_type"),
                    rs.getLong("amount"),rs.getString("outcome"),rs.getInt("rev")),id,txn,selected);
        var events=db.query("select * from audit_event where merchant=? and txn=? and rev<=? order by version",
            (rs,n)->new Event(rs.getString("state"),rs.getString("actor"),rs.getString("note"),rs.getInt("rev"),
                rs.getString("created_at")),id,txn,selected);
        return new Detail(rows.getFirst(),evidence,events);
    }
}
