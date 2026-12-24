package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.stream.Collectors;
import static cn.ledgerflow.Partitions.Part;
import static cn.ledgerflow.Rules.Payment;

@Service
class Reconciler {
    private final JdbcTemplate db;
    private final String node;

    Reconciler(JdbcTemplate db,@Value("${ledger.node}") String node){
        this.db=db;
        this.node=node;
        if(!node.matches("[a-zA-Z0-9_-]{1,64}")) throw new IllegalArgumentException("节点名无效");
    }

    record Entry(String txn,boolean local,Payment payment){}
    record Ticket(String txn,String category,String state,int version){}
    record Result(String txn,String category,String type,Long local,Long channel,int copies,Ticket ticket,boolean changed){}

    private Result compare(String txn,List<Entry> rows,Ticket previous){
        var local=rows.stream().filter(Entry::local).map(Entry::payment).findFirst().orElse(null);
        var channel=rows.stream().filter(r->!r.local()).map(Entry::payment).toList();
        String category=Rules.classify(local,channel);
        boolean changed=previous==null ? !category.equals("MATCH") : !category.equals(previous.category());
        var ticket=changed ? new Ticket(txn,category,category.equals("MATCH")?"RESOLVED":"OPEN",
                previous==null?1:previous.version()+1) : previous;
        return new Result(txn,category,local==null?channel.getFirst().type():local.type(),
            local==null?null:local.amount(),channel.isEmpty()?null:channel.getFirst().amount(),
            channel.size(),ticket,changed);
    }

    void execute(Part p){
        var tickets=db.query("select * from ticket where merchant=? and txn>? and txn<=?",
                (rs,n)->new Ticket(rs.getString("txn"),rs.getString("category"),rs.getString("state"),rs.getInt("version")),
                p.id(),p.lo(),p.hi()).stream().collect(Collectors.toUnmodifiableMap(Ticket::txn,t->t));
        var groups=db.query("""
                select txn,source_kind,flow_type,amount,outcome from evidence
                where merchant=? and txn>? and txn<=? and rev<=? order by txn,source_kind,source_id
                """,(rs,n)->new Entry(rs.getString(1),rs.getString(2).equals("LOCAL"),
                    new Payment(rs.getString(3),rs.getLong(4),rs.getString(5))),p.id(),p.lo(),p.hi(),p.rev())
                .stream().collect(Collectors.groupingBy(Entry::txn));
        var results=groups.keySet().stream().sorted().map(key->compare(key,groups.get(key),tickets.get(key))).toList();
        batch("insert into recon_delta(merchant,rev,txn,category,state,version) values(?,?,?,?,?,?)",
            results.stream().filter(Result::changed).map(Result::ticket)
                  .map(t->new Object[]{p.id(),p.rev(),t.txn(),t.category(),t.state(),t.version()}).toList());
        batch("insert into result_line(merchant,rev,txn,category,flow_type,local_amount,channel_amount,copies,ticket_state) values(?,?,?,?,?,?,?,?,?)",
            results.stream().map(r->new Object[]{p.id(),p.rev(),r.txn(),r.category(),r.type(),r.local(),r.channel(),r.copies(),
                r.ticket()==null?"NONE":r.ticket().state()}).toList());
        long diffs=results.stream().filter(r->!r.category().equals("MATCH")).count();
        int duplicates=results.stream().mapToInt(r->Math.max(0,r.copies()-1)).sum();
        db.update("""
            update recon_part set phase='DONE',worker=?,total=?,diffs=?,duplicates=?
            where merchant=? and rev=? and part_no=?
            """,node,results.size(),diffs,duplicates,p.id(),p.rev(),p.number());
    }
    private void batch(String sql,List<Object[]> values){
        for(int i=0;i<values.size();i+=500)
            db.batchUpdate(sql,values.subList(i,Math.min(i+500,values.size())));
    }
}
