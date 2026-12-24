package cn.ledgerflow;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.security.Principal;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

@RestController
@RequestMapping("/api")
class Api {
    private final Ledger ledger;
    private final Queries queries;
    private final Security security;
    private final Outbox outbox;
    Api(Ledger ledger, Queries queries, Security security,Outbox outbox){
        this.ledger=ledger;this.queries=queries;this.security=security;this.outbox=outbox;
    }
    @PostMapping("/{id}/events/retry") Reply retry(Principal p,@PathVariable String id){
        allow(p,"admin");
        ledger.scope(id,false);
        return ok(Map.of("queued",outbox.retry(id)));
    }
    record Reply(boolean success,Object data,String error){}
    record Access(String csrf,String demoKey){}
    private Reply ok(Object data){return new Reply(true,data,null);}
    private void allow(Principal p,String id){
        if(!p.getName().equals("admin") && !p.getName().equals(id)) throw new Fault(403,"无权访问该商户");
    }
    @GetMapping("/access") Reply access(CsrfToken token,HttpServletRequest req){
        boolean local=Set.of("localhost","127.0.0.1").contains(req.getServerName());
        return ok(new Access(token.getToken(),local?security.key():null));
    }
    @PostMapping("/import") Reply ingest(Principal p,@RequestParam String kind,@RequestParam MultipartFile file) throws IOException{
        allow(p,"admin");
        int inserted=ledger.ingest(kind,new String(file.getBytes(),UTF_8),p.getName());
        return ok(Map.of("inserted",inserted));
    }
    @GetMapping("/{id}/board") Reply board(Principal p,@PathVariable String id){
        allow(p,id);return ok(queries.board(id));
    }
    @PostMapping("/{id}/runs") Reply enqueue(Principal p,@PathVariable String id){
        allow(p,"admin");return ok(Map.of("queued",ledger.enqueue(id)));
    }
    @GetMapping("/{id}/items") Reply items(Principal p,@PathVariable String id,
            @RequestParam(defaultValue="0") int rev,@RequestParam(defaultValue="ALL") String filter,
            @RequestParam(defaultValue="") String q,@RequestParam(defaultValue="1") int page){
        allow(p,id);return ok(queries.search(id,rev,filter,q,page));
    }
    @GetMapping("/{id}/items/{txn}") Reply detail(Principal p,@PathVariable String id,@PathVariable String txn,
            @RequestParam(defaultValue="0") int rev){
        allow(p,id); return ok(queries.detail(id,Csv.requireTxn(txn),rev));
    }
    @PostMapping("/{id}/items/{txn}/review") Reply review(Principal p,@PathVariable String id,@PathVariable String txn,
            @RequestParam int version,@RequestParam String note){
        allow(p,id); ledger.review(id,Csv.requireTxn(txn),version,note,p.getName());return ok(Map.of("reviewed",true));
    }
    @ExceptionHandler(Fault.class) ResponseEntity<Reply> failure(Fault e){
        return ResponseEntity.status(e.code).body(new Reply(false,null,e.getMessage()));
    }
    @ExceptionHandler(IllegalArgumentException.class) ResponseEntity<Reply> invalid(IllegalArgumentException e){
        return ResponseEntity.badRequest().body(new Reply(false,null,e.getMessage()));
    }
}
