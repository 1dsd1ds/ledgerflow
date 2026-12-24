package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.Optional;

@Component
class Partitions {
    record Part(String id,int rev,int number,String lo,String hi){}
    private final JdbcTemplate db;
    private final int size;

    Partitions(JdbcTemplate db,@Value("${ledger.part-size:4000}") int size){
        this.db=db;
        if(size<1 || size>50000) throw new IllegalArgumentException("分片大小须在 1 到 50000 之间");
        this.size=size;
    }

    // 在商户锁内冻结输入。按原始行估算边界，边界交易的重复记录全部归入左片。
    void prepare(String id,int rev){
        if(db.queryForObject("select count(*) from recon_part where merchant=? and rev=?",Integer.class,id,rev)>0){
            db.update("update recon_part set phase='READY' where merchant=? and rev=? and phase='FAILED'",id,rev);
            return;
        }
        long started=System.currentTimeMillis();
        String end=db.queryForObject("select txn from evidence where merchant=? order by txn desc limit 1",String.class,id);
        String lower="";
        for(int number=1;!lower.equals(end);number++){
            String upper=db.queryForList("select txn from evidence where merchant=? and txn>? order by txn limit 1 offset ?",
                    String.class,id,lower,size-1).stream().findFirst().orElse(end);
            db.update("insert into recon_part(merchant,rev,part_no,lo,hi,phase,started_ms) values(?,?,?,?,?,'READY',?)",
                    id,rev,number,lower,upper,started);
            lower=upper;
        }
    }

    Optional<Part> claim(){
        return db.query("""
                select merchant,rev,part_no,lo,hi from recon_part where phase='READY'
                order by merchant,rev,part_no limit 1 for update skip locked
                """,(rs,n)->new Part(rs.getString(1),rs.getInt(2),rs.getInt(3),rs.getString(4),rs.getString(5)))
                .stream().findFirst();
    }

    void failed(Part p){
        int changed=db.update("""
            update recon_part set phase='FAILED' where merchant=? and rev=? and part_no=? and phase='READY'
            """,p.id(),p.rev(),p.number());
        if(changed==1) db.update("update scope_state set queued=0,failed=1 where merchant=? and rev=?",p.id(),p.rev());
    }
}
