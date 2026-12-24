package cn.ledgerflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:tests;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "ledger.seed=false","ledger.poll-ms=100","ledger.demo=true"})
@AutoConfigureMockMvc(printOnlyOnFailure=false, print=org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PlatformTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    ResultActions upload(String kind,byte[] data) throws Exception {
        return mvc.perform(multipart("/api/import").file(new MockMultipartFile("file",data))
                .param("kind",kind).with(user("admin")).with(csrf()));
    }
    byte[] fixture(String name) throws Exception {
        return new ClassPathResource("cases/full/"+name+".csv").getContentAsByteArray();
    }
    ResultActions read(String uri,String who) throws Exception {
        return mvc.perform(get("/api/"+uri).with(user(who)));
    }
    ResultActions run(String id) throws Exception {
        return mvc.perform(post("/api/"+id+"/runs").with(user("admin")).with(csrf()));
    }
    void await(String id, int rev) throws Exception {
        for (int i=0;i<400;i++) {
            var response=read(id+"/board",id).andExpect(status().isOk()).andReturn().getResponse();
            if(json.readTree(response.getContentAsByteArray()).path("data").path("completed").asInt()==rev) return;
            Thread.sleep(100);
        }
        fail("对账任务超时");
    }
    @Test @Order(1) void loginIsolationAndCsrf() throws Exception {
        mvc.perform(get("/api/access")).andExpect(status().isOk()).andExpect(jsonPath("$.data.csrf").isNotEmpty());
        mvc.perform(get("/api/M01/board")).andExpect(status().isUnauthorized());
        read("M02/board","M01").andExpect(status().isForbidden());
        mvc.perform(post("/api/M01/runs").with(user("admin"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/M01/runs").with(user("M01")).with(csrf())).andExpect(status().isForbidden());
        read("M01/board","M01").andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        run("M01").andExpect(status().isConflict());
    }
    @Test @Order(1) void onlyAdminCanRetryWithCsrfAndKeysAreCanonical() throws Exception {
        var retry="/api/M01/events/retry";
        mvc.perform(post(retry).with(user("admin"))).andExpect(status().isForbidden());
        mvc.perform(post(retry).with(user("M01")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(retry).with(user("admin")).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.queued").value(0));
        read("M01/items/t1","M01").andExpect(status().isBadRequest());
        mvc.perform(post("/api/M01/items/t1/review").with(user("M01")).with(csrf())
                .param("version","1").param("note","确认")).andExpect(status().isBadRequest());
    }
    @Test @Order(2) void invalidBatchAndIdempotentReimport() throws Exception {
        upload("LOCAL","oops".getBytes(UTF_8)).andExpect(status().isBadRequest());
        upload("LOCAL",fixture("local")).andExpect(status().isOk()).andExpect(jsonPath("$.data.inserted").value(16500));
        upload("LOCAL",fixture("local")).andExpect(status().isOk()).andExpect(jsonPath("$.data.inserted").value(0));
        String csv="merchant_id,order_id,txn_id,type,amount_fen,status\nM01,O9,T9,PAY,5,SUCCESS\nM02,O000001,T000001-0,PAY,8,SUCCESS";
        upload("LOCAL",csv.getBytes(UTF_8)).andExpect(status().isConflict());
        upload("CHANNEL",fixture("channel_1")).andExpect(status().isOk());
    }
    @Test @Order(3) void everyBusinessKeyMatchesIndependentAnswersInBothRounds() throws Exception {
        for(int stage:List.of(1,2)){
            if(stage==2) upload("CHANNEL",fixture("channel_2")).andExpect(status().isOk());
            for(String id:List.of("M01","M02")) run(id).andExpect(status().isOk());
            for(String id:List.of("M01","M02")) await(id,stage+1);
            var actual=db.query("select merchant,txn,category from result_line where rev=?",
                    (rs,n)->Map.entry(rs.getString(1)+"/"+rs.getString(2),rs.getString(3)),stage+1)
                    .stream().collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue));
            assertEquals(17500,actual.size());
            for(String row:new String(fixture("expected"),UTF_8).lines().skip(1).toList()){
                String[] v=row.split(",");
                assertEquals(v[1+stage],actual.get(v[0]+"/"+v[1]),row);
            }
        }
        assertEquals(35000,db.queryForObject("select count(*) from result_line",Integer.class));
        assertEquals(1000,db.queryForObject("select count(*) from ticket where state='RESOLVED'",Integer.class));
        assertEquals(5500,db.queryForObject("select count(*) from ticket",Integer.class));
        run("M01").andExpect(status().isOk()).andExpect(jsonPath("$.data.queued").value(false));
    }
    @Test @Order(4) void historyFiltersAndRawEvidence() throws Exception {
        read("M02/items?q=T000003-0&filter=RESOLVED","M02").andExpect(jsonPath("$.data.total").value(1));
        read("M02/items?rev=2&q=T000003-0&filter=LOCAL_ONLY","M02").andExpect(jsonPath("$.data.total").value(1));
        read("M02/items?page=-2","M02").andExpect(status().isBadRequest());
        read("M02/items?filter=BAD","M02").andExpect(status().isBadRequest());
        read("M01/items/T000003-0","M01").andExpect(jsonPath("$.data.item.category").value("AMOUNT_DIFF"));
        read("M02/items/T000003-0","M02").andExpect(jsonPath("$.data.events.length()").value(2))
            .andExpect(jsonPath("$.data.evidence.length()").value(2));
        read("M01/items/T000004-0","M01").andExpect(jsonPath("$.data.evidence.length()").value(3));
        read("M02/items/T000003-0","M01").andExpect(status().isForbidden());
        read("M02/items/T999","M02").andExpect(status().isNotFound());
        read("M01/board","admin").andExpect(jsonPath("$.data.history.length()").value(2));
    }
    int review() throws Exception {
        return mvc.perform(post("/api/M01/items/T000003-0/review").param("version","1").param("note","已向渠道提交工单")
                .with(user("M01")).with(csrf())).andReturn().getResponse().getStatus();
    }
    @Test @Order(5) void concurrentReviewRecordsOneDecision() throws Exception {
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var a=pool.submit(this::review);
            var b=pool.submit(this::review);
            assertEquals(List.of(200,409),List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS)).stream().sorted().toList());
        }
        read("M01/items/T000003-0","M01").andExpect(jsonPath("$.data.item.state").value("REVIEWED"))
            .andExpect(jsonPath("$.data.events.length()").value(2));
    }
    @Test @Order(6) void usableWebConsole() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
    }
}
