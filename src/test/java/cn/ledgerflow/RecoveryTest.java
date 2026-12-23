package cn.ledgerflow;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:recovery;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "ledger.seed=false","ledger.poll-ms=3600000"})
class RecoveryTest {
    @Autowired JdbcTemplate db;
    @Autowired Ledger ledger;
    @Autowired Queries queries;
    @Autowired Reconciler engine;
    @Autowired TransactionTemplate tx;
    @Autowired Worker worker;

    private String fixture(String file) throws Exception {
        return new ClassPathResource(file+".csv").getContentAsString(StandardCharsets.UTF_8);
    }
    @Test void rolledBackWorkerLeavesNoPartialRowsAndQueueCanBeReplayed() throws Exception {
        ledger.ingest("LOCAL",fixture("demo/local"),"admin");
        ledger.ingest("CHANNEL",fixture("demo/channel_1"),"admin");
        assertTrue(ledger.enqueue("M01"));
        tx.executeWithoutResult(status->{
            var scope=ledger.scope("M01",true);
            engine.execute(scope.merchant(),scope.rev());
            assertEquals(17,db.queryForObject("select count(*) from result_line",Integer.class));
            status.setRollbackOnly();
        });
        assertTrue(queries.board("M01").queued());
        assertEquals(0,db.queryForObject("select count(*) from result_line",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from ticket",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from audit_event",Integer.class));
        worker.poll();
        assertEquals(17,queries.board("M01").total());
        ledger.enqueue("M02");
        worker.poll();
        checkAnswers(1);
        ledger.ingest("CHANNEL",fixture("demo/channel_2"),"admin");
        for(String id:List.of("M01","M02")){
            ledger.enqueue(id);
            worker.poll();
        }
        checkAnswers(2);
        assertEquals(1,queries.search("M01",0,"RESOLVED","",1).total());
        assertEquals(1,queries.search("M02",0,"RESOLVED","",1).total());
        assertEquals(2,queries.detail("M02","T000003-0",0).events().size());
        assertEquals(1,queries.detail("M02","T000003-0",2).events().size());
    }
    void checkAnswers(int stage) throws Exception {
        var rows=db.query("select merchant,txn,category from result_line where rev=?",
                (rs,n)->Map.entry(rs.getString(1)+"/"+rs.getString(2),rs.getString(3)),stage+1)
            .stream().collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
        assertEquals(35,rows.size());
        for(String line:fixture("cases/sample").lines().skip(1).toList()){
            var row=line.split(",");
            assertEquals(row[stage+1],rows.get(row[0]+"/"+row[1]));
        }
    }
}
