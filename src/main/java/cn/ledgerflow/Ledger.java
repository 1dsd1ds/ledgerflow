package cn.ledgerflow;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class Ledger {
    private final JdbcTemplate db;
    private final Partitions parts;
    Ledger(JdbcTemplate db, Partitions parts){ this.db=db; this.parts=parts; }

    record Scope(String merchant,int rev,int completed,boolean queued,boolean failed){}
    Scope scope(String id,boolean lock){
        if(!Set.of("M01","M02").contains(id)) throw new Fault(404,"商户不存在");
        return db.queryForObject("select * from scope_state where merchant=?"+(lock?" for update":""),
            (rs,n)->new Scope(id,rs.getInt("rev"),rs.getInt("completed"),rs.getBoolean("queued"),rs.getBoolean("failed")),id);
    }

    private Map<String,Csv.Line> existing(String id,String source,List<String> keys){
        var sql=new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(db);
        return java.util.stream.IntStream.range(0,(keys.size()+499)/500).boxed().flatMap(i->
            sql.query("select * from evidence where merchant=:id and source_kind=:kind and source_id in (:keys)",
                Map.of("id",id,"kind",source,"keys",keys.subList(i*500,Math.min(i*500+500,keys.size()))),
                (rs,n)->Map.entry(rs.getString("source_id"),new Csv.Line(id,rs.getString("ref_id"),rs.getString("txn"),
                    new Rules.Payment(rs.getString("flow_type"),rs.getLong("amount"),rs.getString("outcome")))))
                .stream()).collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,Map.Entry::getValue));
    }

    @Transactional
    public int ingest(String source,String csv,String actor){
        var groups=Csv.read(source,csv).stream().collect(Collectors.groupingBy(Csv.Line::merchant));
        // 统一加锁顺序，避免含多个商户的文件互相等待。
        return groups.keySet().stream().sorted().mapToInt(id -> append(id,source,groups.get(id),actor)).sum();
    }

    private int append(String id,String source,List<Csv.Line> input,String actor){
        var s=scope(id,true);
        if(s.queued() || s.failed()) throw Fault.conflict("请先完成当前对账或重试失败任务");
        Function<Csv.Line,String> key = source.equals("LOCAL") ? Csv.Line::txn : Csv.Line::ref;
        var incoming=input.stream().collect(Collectors.toUnmodifiableMap(key,Function.identity(),(a,b)->{
            if(!a.equals(b)) throw Fault.conflict("同一条流水在文件内内容冲突");
            return a;
        }));
        var old=existing(id,source,List.copyOf(incoming.keySet()));
        var added=incoming.values().stream().filter(row->{
            var prior=old.get(key.apply(row));
            if(prior!=null && !prior.equals(row)) throw Fault.conflict("已有流水与本次内容不符，整批未写入");
            return prior==null;
        }).toList();
        if(added.isEmpty()) return 0;
        int rev=s.rev()+1;
        db.batchUpdate("insert into evidence(merchant,source_kind,source_id,txn,ref_id,flow_type,amount,outcome,rev) values(?,?,?,?,?,?,?,?,?)",
            added,500,(ps,v)->{
                ps.setString(1,id); ps.setString(2,source); ps.setString(3,key.apply(v));
                ps.setString(4,v.txn()); ps.setString(5,v.ref()); ps.setString(6,v.payment().type());
                ps.setLong(7,v.payment().amount()); ps.setString(8,v.payment().status()); ps.setInt(9,rev);
            });
        db.update("insert into imports(merchant,rev,source_kind,row_count,actor) values(?,?,?,?,?)",id,rev,source,added.size(),actor);
        db.update("update scope_state set rev=?,failed=0 where merchant=?",rev,id);
        return added.size();
    }

    @Transactional
    public boolean enqueue(String id){
        var s=scope(id,true);
        if(s.rev()==0) throw Fault.conflict("请先导入账单");
        if(s.queued() || s.completed()==s.rev()) return false;
        parts.prepare(id,s.rev());
        db.update("update scope_state set queued=1,failed=0 where merchant=?",id);
        return true;
    }

    @Transactional
    public void review(String id,String txn,int version,String note,String actor){
        if(note.isBlank() || note.length()>200 || version<1) throw new IllegalArgumentException("请填写 1 至 200 字的复核意见并检查版本");
        var s=scope(id,true);
        if(s.rev()!=s.completed()) throw Fault.conflict("有新账单，请先完成对账");
        int changed=db.update("update ticket set state='REVIEWED',version=version+1 where merchant=? and txn=? and version=? and state='OPEN'",
                id,txn,version);
        if(changed!=1) throw Fault.conflict("工单状态已变化，请刷新后重试");
        db.update("insert into audit_event(merchant,txn,version,rev,state,actor,note) values(?,?,?,?,'REVIEWED',?,?)",
                id,txn,version+1,s.completed(),actor,note.strip());
        db.update("insert into event_outbox(event_id,merchant,rev,txn,version,state) values(?,?,?,?,?,'REVIEWED')",
                id+":"+txn+":"+(version+1),id,s.completed(),txn,version+1);
    }
}
