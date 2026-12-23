package cn.ledgerflow;

import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Worker {
    private final TransactionTemplate transaction;
    private final JdbcTemplate db;
    private final Reconciler engine;
    Worker(TransactionTemplate transaction,JdbcTemplate db,Reconciler engine){
        this.transaction=transaction;this.db=db;this.engine=engine;
    }
    record Job(String id,int rev){}
    static class JobFailure extends RuntimeException {
        final Job job;
        JobFailure(Job job,Exception cause){super(cause);this.job=job;}
    }

    // 锁和结果在同一事务内。进程中断时结果回滚，已提交的排队标志仍保留。
    @Scheduled(fixedDelayString="${ledger.poll-ms}")
    public void poll(){
        try {
            transaction.executeWithoutResult(tx->{
                var jobs=db.query("select merchant,rev from scope_state where queued=1 order by merchant limit 1 for update skip locked",
                        (rs,n)->new Job(rs.getString(1),rs.getInt(2)));
                if(jobs.isEmpty()) return;
                var job=jobs.getFirst();
                try {engine.execute(job.id(),job.rev());}
                catch(Exception ex){throw new JobFailure(job,ex);}
            });
        } catch(JobFailure failure){
            var job=failure.job;
            LoggerFactory.getLogger(Worker.class).error("任务回滚 {} / {}",job.id(),job.rev(),failure);
            db.update("update scope_state set queued=0,failed=1 where merchant=? and rev=? and queued=1",job.id(),job.rev());
        }
    }
}
