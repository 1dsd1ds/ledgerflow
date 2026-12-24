package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.util.backoff.FixedBackOff;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.concurrent.CompletableFuture;

@Component
@ConditionalOnProperty(name="ledger.events.enabled",havingValue="true")
class EventTransport {
    private final Outbox outbox;
    private final KafkaTemplate<String,String> kafka;
    private final String topic;
    private final boolean online;

    EventTransport(Outbox outbox,KafkaTemplate<String,String> kafka,
                   @Value("${ledger.topic}") String topic,@Value("${ledger.kafka}") boolean online){
        this.outbox=outbox;this.kafka=kafka;this.topic=topic;this.online=online;
    }

    // 收件事务出错时不跳过消息。无法解析的外部输入交给默认恢复器记录。
    @Bean
    static DefaultErrorHandler inboxErrors(){
        var handler=new DefaultErrorHandler(new FixedBackOff(1000,FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.addNotRetryableExceptions(IllegalArgumentException.class);
        return handler;
    }

    @Scheduled(fixedDelay=300)
    public void relay(){
        outbox.drain(msg->{
            if(online) return kafka.send(topic,msg.key(),msg.body());
            outbox.receive(msg.body());
            return CompletableFuture.completedFuture(null);
        });
    }

    @KafkaListener(topics="${ledger.topic}",groupId="${ledger.topic}.inbox",autoStartup="${ledger.kafka}")
    public void consume(String payload){
        outbox.receive(payload);
    }
}
