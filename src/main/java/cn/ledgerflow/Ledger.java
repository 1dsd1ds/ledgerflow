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
    Ledger(JdbcTemplate db){ this.db=db; }

    record Scope(String merchant,int rev,int completed,boolean queued,boolean failed){}
    Scope scope(String id,boolean lock){
        if(!Set.of("M01","M02").contains(id)) throw new Fault(404,"商户不存在");
        return db.queryForObject("select * from scope_state where merchant=?"+(lock?" for update":""),
            (rs,n)->new Scope(id,rs.getInt("rev"),rs.getInt("completed"),rs.getBoolean("queued"),rs.getBoolean("failed")),id);
    }

    List<Csv.Line> lines(String id,String source){
        return db.query("select * from evidence where merchant=? and source_kind=?",
            (rs,n)->new Csv.Line(id,rs.getString("ref_id"),rs.getString("txn"),
                new Rules.Payment(rs.getString("flow_type"),rs.getLong("amount"),rs.getString("outcome"))), id,source);
    }

    @Transactional
    public int ingest(String source,String csv,String actor){
        var groups=Csv.read(source,csv).stream().collect(Collectors.groupingBy(Csv.Line::merchant));
        // 统一加锁顺序，避免含多个商户的文件互相等待。
        return groups.keySet().stream().sorted().mapToInt(id -> append(id,source,groups.get(id),actor)).sum();
    }

    private int append(String id,String source,List<Csv.Line> input,String actor){
        var s=scope(id,true);
        if(s.queued()) throw Fault.conflict("正在对账，请稍后导入");
        Function<Csv.Line,String> key = source.equals("LOCAL") ? Csv.Line::txn : Csv.Line::ref;
        var old=lines(id,source).stream().collect(Collectors.toUnmodifiableMap(key,Function.identity()));
        var incoming=input.stream().collect(Collectors.toUnmodifiableMap(key,Function.identity(),(a,b)->{
            if(!a.equals(b)) throw Fault.conflict("同一条流水在文件内内容冲突");
            return a;
        }));
        var added=incoming.values().stream().filter(row->{
            var prior=old.get(key.apply(row));
            if(prior!=null && !prior.equals(row)) throw Fault.conflict("已有流水与本次内容不符，整批未写入");
            return prior==null;
        }).toList();
        if(added.isEmpty()) return 0;
        int rev=s.rev()+1;
        db.batchUpdate("insert into evidence(merchant,source_kind,source_id,txn,ref_id,flow_type,amount,outcome,rev) values(?,?,?,?,?,?,?,?,?)",
            added.stream().map(v->new Object[]{id,source,key.apply(v),v.txn(),v.ref(),v.payment().type(),
                v.payment().amount(),v.payment().status(),rev}).toList());
        db.update("insert into imports(merchant,rev,source_kind,row_count,actor) values(?,?,?,?,?)",id,rev,source,added.size(),actor);
        db.update("update scope_state set rev=?,failed=0 where merchant=?",rev,id);
        return added.size();
    }

    @Transactional
    public boolean enqueue(String id){
        var s=scope(id,true);
        if(s.rev()==0) throw Fault.conflict("请先导入账单");
        if(s.queued() || s.completed()==s.rev()) return false;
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
    }
}
