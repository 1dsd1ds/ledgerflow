package cn.ledgerflow;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:checkpoint;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "ledger.seed=false","ledger.poll-ms=3600000","ledger.part-size=2","ledger.events.enabled=false"})
class CheckpointTest {
    @Autowired Ledger ledger;
    @Autowired Queries queries;
    @Autowired Worker worker;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate tx;

    static final String LOCAL="merchant_id,order_id,txn_id,type,amount_fen,status\n";
    static final String CHANNEL="row_id,merchant_id,txn_id,type,amount_fen,status\n";
    int resultCount(int revision) {
        return db.queryForObject("select count(*) from result_line where merchant='M01' and rev=?",Integer.class,revision);
    }
    @Test void onlyCompleteRevisionsAreVisibleAndRollbackReplaysOnePart() {
        ledger.ingest("LOCAL",LOCAL+"M01,O1,T1,PAY,10,SUCCESS\nM01,O2,T2,PAY,15,SUCCESS\nM01,O2,T3,REFUND,8,SUCCESS\nM01,O4,T4,PAY,18,SUCCESS\nM01,O5,T5,PAY,9,SUCCESS","admin");
        ledger.enqueue("M01");
        worker.poll();
        assertEquals(2,resultCount(1));
        assertEquals(0,queries.board("M01").total());
        assertEquals(0,queries.search("M01",0,"ALL","",1).total());
        assertEquals(0,db.queryForObject("select count(*) from ticket",Integer.class));
        assertFalse(ledger.enqueue("M01"));
        assertThrows(Fault.class,()->ledger.ingest("CHANNEL",CHANNEL+"X,M01,T1,PAY,10,SUCCESS","admin"));
        tx.executeWithoutResult(status->{
            worker.poll();
            assertEquals(4,resultCount(1));
            status.setRollbackOnly();
        });
        assertEquals(2,resultCount(1));
        worker.poll();
        assertEquals(4,resultCount(1));
        worker.poll();
        assertEquals(5,queries.board("M01").diffs());
        ledger.review("M01","T1",1,"已核对","M01");
        ledger.ingest("CHANNEL",CHANNEL+"X,M01,T1,PAY,10,SUCCESS\nY,M01,T1,PAY,10,SUCCESS\nZ,M01,T2,PAY,16,SUCCESS","admin");
        ledger.enqueue("M01");
        worker.poll();
        assertEquals("REVIEWED",queries.detail("M01","T1",0).item().state());
        assertEquals(5,queries.board("M01").diffs());
        for(int i=0;i<5;i++) worker.poll();
        assertEquals(4,queries.board("M01").diffs());
        assertEquals(1,queries.board("M01").duplicates());
        assertEquals("RESOLVED",queries.detail("M01","T1",0).item().state());
        assertEquals(List.of("OPEN","REVIEWED","RESOLVED"),
           queries.detail("M01","T1",0).events().stream().map(Queries.Event::state).toList());
        assertEquals(8,db.queryForObject("select count(*) from event_outbox",Integer.class));
    }
}
