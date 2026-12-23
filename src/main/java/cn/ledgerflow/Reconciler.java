package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;
import static java.util.function.Function.identity;

@Service
class Reconciler {
    private final JdbcTemplate db;
    private final Ledger ledger;
    private final String node;
    Reconciler(JdbcTemplate db, Ledger ledger,@Value("${ledger.node}") String node){
        this.db=db; this.ledger=ledger; this.node=node;
        if(!node.matches("[a-zA-Z0-9_-]{1,64}")) throw new IllegalArgumentException("节点名无效");
    }
    record Ticket(String txn,String category,String state,int version){}
    record Result(String txn,String category,String type,Long local,Long channel,int copies, Ticket ticket, boolean changed){}

    private Result compare(String txn,Rules.Payment local,List<Rules.Payment> channel,Ticket previous){
        String category=Rules.classify(local,channel);
        boolean changed=previous==null ? !category.equals("MATCH") : !category.equals(previous.category());
        var ticket=changed ? new Ticket(txn,category,category.equals("MATCH")?"RESOLVED":"OPEN",
                previous==null?1:previous.version()+1) : previous;
        return new Result(txn,category,local==null?channel.getFirst().type():local.type(),
            local==null?null:local.amount(),channel.isEmpty()?null:channel.getFirst().amount(),
            channel.size(),ticket,changed);
    }

    void execute(String id,int rev){
        long started=System.nanoTime();
        var local=ledger.lines(id,"LOCAL").stream().collect(Collectors.toUnmodifiableMap(Csv.Line::txn,Csv.Line::payment));
        var channels=ledger.lines(id,"CHANNEL").stream().collect(Collectors.groupingBy(Csv.Line::txn,
                Collectors.mapping(Csv.Line::payment,Collectors.toUnmodifiableList())));
        var tickets=db.query("select * from ticket where merchant=?",(rs,n)->new Ticket(rs.getString("txn"),
            rs.getString("category"),rs.getString("state"),rs.getInt("version")),id).stream()
            .collect(Collectors.toUnmodifiableMap(Ticket::txn,identity()));
        var results=java.util.stream.Stream.concat(local.keySet().stream(),channels.keySet().stream())
            .distinct().sorted().map(k->compare(k,local.get(k),channels.getOrDefault(k,List.of()),tickets.get(k))).toList();

        var changes=results.stream().filter(Result::changed).map(Result::ticket).toList();
        batch("insert into ticket(category,state,version,merchant,txn) values(?,?,?,?,?)",changes.stream()
            .filter(t->t.version()==1).map(t->args(t,id)).toList());
        batch("update ticket set category=?,state=?,version=? where merchant=? and txn=?",changes.stream()
            .filter(t->t.version()>1).map(t->args(t,id)).toList());
        batch("insert into audit_event(merchant,txn,version,rev,state,actor,note) values(?,?,?,?,?,?,?)",
            changes.stream().map(t->new Object[]{id,t.txn(),t.version(),rev,t.state(),node,
                    t.state().equals("RESOLVED")?"补单后两侧匹配":"对账发现差异"}).toList());
        batch("insert into result_line(merchant,rev,txn,category,flow_type,local_amount,channel_amount,copies,ticket_state) values(?,?,?,?,?,?,?,?,?)",
            results.stream().map(r->new Object[]{id,rev,r.txn(),r.category(),r.type(),r.local(),r.channel(),r.copies(),
                r.ticket()==null?"NONE":r.ticket().state()}).toList());
        long diffs=results.stream().filter(r->!r.category().equals("MATCH")).count();
        int duplicates=results.stream().mapToInt(r->Math.max(0,r.copies()-1)).sum();
        db.update("insert into recon_run(merchant,rev,worker,total,diffs,duplicates,elapsed_ms) values(?,?,?,?,?,?,?)",
                id,rev,node,results.size(),diffs,duplicates,(System.nanoTime()-started)/1_000_000);
        db.update("update scope_state set completed=?,queued=0,failed=0 where merchant=?",rev,id);
    }
    private Object[] args(Ticket t,String id){return new Object[]{t.category(),t.state(),t.version(),id,t.txn()};}
    private void batch(String sql,List<Object[]> values){
        for(int i=0;i<values.size();i+=500)
            db.batchUpdate(sql,values.subList(i,Math.min(i+500,values.size())));
    }
}
