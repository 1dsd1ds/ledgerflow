package cn.ledgerflow;

import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Worker {
    private final TransactionTemplate transaction;
    private final Partitions parts;
    private final Reconciler engine;
    private final Publication publication;
    Worker(TransactionTemplate transaction,Partitions parts,Reconciler engine,Publication publication){
        this.transaction=transaction;
        this.parts=parts;
        this.engine=engine;
        this.publication=publication;
    }

    static class PartFailure extends RuntimeException {
        final Partitions.Part part;
        PartFailure(Partitions.Part part,Exception cause){super(cause);this.part=part;}
    }

    @Scheduled(fixedDelayString="${ledger.poll-ms}")
    public void poll(){
        try {
            transaction.executeWithoutResult(tx->parts.claim().ifPresent(p->{
                try {engine.execute(p);}
                catch(Exception ex){throw new PartFailure(p,ex);}
            }));
        } catch(PartFailure failure){
            LoggerFactory.getLogger(Worker.class).error("分片已回滚 {}",failure.part,failure);
            transaction.executeWithoutResult(tx->parts.failed(failure.part));
        }
        transaction.executeWithoutResult(tx->publication.finish());
    }
}
