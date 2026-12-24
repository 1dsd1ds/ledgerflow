package cn.ledgerflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:delivery;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "ledger.seed=false","ledger.poll-ms=3600000","ledger.events.enabled=false"})
class MessagingTest {
    @Autowired Ledger ledger;
    @Autowired JdbcTemplate db;
    @Autowired Worker worker;
    @Autowired TransactionTemplate tx;
    @Autowired Queries queries;
    @Autowired ObjectMapper mapper;
    @Autowired Outbox outbox;

    @Test void eventSurvivesTransportFailureAndDuplicateDeliveryIsHarmless() {
        ledger.ingest("LOCAL",CheckpointTest.LOCAL+"M01,O1,T1,PAY,10,SUCCESS","admin");
        ledger.enqueue("M01");
        worker.poll();
        assertEquals(1,db.queryForObject("select count(*) from event_outbox",Integer.class));
        outbox.drain(msg->java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("broker down")));
        assertEquals(1,db.queryForObject("select attempts from event_outbox",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from event_inbox",Integer.class));
        db.update("update event_outbox set due_ms=0,attempts=4");
        outbox.drain(msg->{throw new IllegalStateException("broker down");});
        assertEquals("DEAD",db.queryForObject("select delivery from event_outbox",String.class));
        assertEquals(0,outbox.retry("M02"));
        assertEquals(1,outbox.retry("M01"));
        outbox.drain(msg->{
            outbox.receive(msg.body());
            outbox.receive(msg.body());
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        });
        assertEquals(1,db.queryForObject("select count(*) from event_inbox",Integer.class));
        assertEquals("SENT",db.queryForObject("select delivery from event_outbox",String.class));
        tx.executeWithoutResult(status->{
            ledger.review("M01","T1",1,"等待补单","M01");
            assertEquals(2,db.queryForObject("select count(*) from event_outbox",Integer.class));
            status.setRollbackOnly();
        });
        assertEquals(1,db.queryForObject("select count(*) from event_outbox",Integer.class));
        var stats=queries.board("M01");
        var data=mapper.valueToTree(stats);
        assertEquals(1,data.path("progress").path("done").asInt());
        assertEquals(1,data.path("events").path("sent").asInt());
        assertEquals(1,data.path("events").path("received").asInt());
    }

    @Test void isolationOfCacheAndDatabaseFallback(){
        var template=mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String,String> ops=mock(ValueOperations.class);
        when(template.opsForValue()).thenReturn(ops);
        when(ops.get("it:counts:M02:7")).thenReturn("[{\"category\":\"MATCH\",\"count\":123}]");
        when(ops.get("it:counts:M01:8")).thenReturn("invalid");
        when(ops.get("it:counts:M01:7")).thenThrow(new IllegalStateException("redis offline"));
        var cache=new SummaryCache(template,mapper,true,"it");
        var expected=List.of(new Queries.Count("MATCH",123));
        assertEquals(expected,cache.load("M02",7,List::of));
        assertEquals(expected,cache.load("M01",8,()->expected));
        assertEquals(List.of(),cache.load("M01",7,List::of));
    }
}
