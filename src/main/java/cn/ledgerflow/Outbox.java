package cn.ledgerflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

@Component
class Outbox {
    record Message(String key,String body){}
    record Event(String id,String merchant,int rev,String txn,int version,String state){}
    record Claim(Event event,int attempts,long lease){}
    record Stats(String transport,long pending,long sent,long dead,long received){}
    record Outcome(Claim claim,CompletableFuture<Boolean> accepted){}
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final String transport;
    Outbox(JdbcTemplate db,TransactionTemplate tx,ObjectMapper mapper,@Value("${ledger.kafka}") boolean kafka){
        this.db=db;this.tx=tx;this.mapper=mapper;transport=kafka?"Kafka":"本地";
    }

    Stats stats(String merchant){
        return db.queryForObject("""
            select sum(case when delivery='PENDING' then 1 else 0 end),
                   sum(case when delivery='SENT' then 1 else 0 end),
                   sum(case when delivery='DEAD' then 1 else 0 end),
                   (select count(*) from event_inbox where merchant=?)
            from event_outbox where merchant=?
            """,(rs,n)->new Stats(transport,rs.getLong(1),rs.getLong(2),rs.getLong(3),rs.getLong(4)),merchant,merchant);
    }

    // 短事务领取消息，网络等待发生在提交之后。过期租约可以再次领取。
    private List<Claim> claim(){
        long now=System.currentTimeMillis();
        var claimed=db.query("""
            select * from event_outbox where delivery='PENDING' and due_ms<=?
            order by due_ms,event_id limit 100 for update skip locked
            """,(rs,n)->new Claim(new Event(rs.getString("event_id"),rs.getString("merchant"),rs.getInt("rev"),
                rs.getString("txn"),rs.getInt("version"),rs.getString("state")),rs.getInt("attempts"),now+30000),now);
        if(!claimed.isEmpty()) db.batchUpdate("update event_outbox set due_ms=? where event_id=?",
                claimed.stream().map(c->new Object[]{c.lease(),c.event().id()}).toList());
        return claimed;
    }

    void drain(Function<Message,CompletableFuture<?>> send){
        var batch=tx.execute(status->claim());
        if(batch==null || batch.isEmpty()) return;
        var attempts=batch.stream().map(c->new Outcome(c,submit(c.event(),send))).toList();
        var args=attempts.stream().map(o->{
            var c=o.claim();
            boolean sent=o.accepted().join();
            int count=c.attempts()+1;
            String state=sent?"SENT":count>=5?"DEAD":"PENDING";
            long next=sent?0:System.currentTimeMillis()+(1000L<<c.attempts());
            return new Object[]{state,count,next,c.event().id(),c.lease()};
        }).toList();
        tx.executeWithoutResult(status->db.batchUpdate("""
            update event_outbox set delivery=?,attempts=?,due_ms=?
            where event_id=? and delivery='PENDING' and due_ms=?
            """,args));
    }

    private CompletableFuture<Boolean> submit(Event e,Function<Message,CompletableFuture<?>> send){
        try {
            var msg=new Message(e.merchant()+":"+e.txn(),mapper.writeValueAsString(e));
            return send.apply(msg).orTimeout(8,TimeUnit.SECONDS).handle((value,error)->error==null);
        } catch(JsonProcessingException | RuntimeException failure){
            return CompletableFuture.completedFuture(false);
        }
    }

    void receive(String body){
        try {
            var event=mapper.readValue(body,Event.class);
            if(event==null || event.id()==null || !event.id().equals(event.merchant()+":"+event.txn()+":"+event.version()))
                throw new IllegalArgumentException("事件标识不一致");
            // 以已提交发件箱为依据。重复投递不会产生第二条收件记录。
            db.update("""
                insert into event_inbox(event_id,merchant,txn,state,version)
                select event_id,merchant,txn,state,version from event_outbox
                where event_id=? and merchant=? and txn=? and version=? and state=? and rev=?
                on duplicate key update event_id=values(event_id)
                """,event.id(),event.merchant(),event.txn(),event.version(),event.state(),event.rev());
        } catch(JsonProcessingException e){
            throw new IllegalArgumentException("事件内容无效",e);
        }
    }

    int retry(String id){
        return db.update("""
            update event_outbox set delivery='PENDING',due_ms=0,attempts=0
            where merchant=? and delivery='DEAD'
            """,id);
    }
}
