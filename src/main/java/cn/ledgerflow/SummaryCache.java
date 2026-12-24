package cn.ledgerflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

@Component
class SummaryCache {
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final String prefix;
    SummaryCache(StringRedisTemplate redis,ObjectMapper mapper,@Value("${ledger.cache}") boolean enabled,
                 @Value("${ledger.cache-prefix}") String prefix){
        this.redis=redis;this.mapper=mapper;this.enabled=enabled;this.prefix=prefix;
    }

    // 只缓存不可变的已发布快照分类统计。工单与分片状态始终从数据库读取。
    List<Queries.Count> load(String id,int rev,Supplier<List<Queries.Count>> source){
        if(!enabled || rev==0) return source.get();
        String key=prefix+":counts:"+id+":"+rev;
        try {
            var encoded=redis.opsForValue().get(key);
            if(encoded!=null){
                var values=List.of(mapper.readValue(encoded,Queries.Count[].class));
                if(values.stream().allMatch(v->v.category()!=null && v.count()>0)) return values;
            }
        } catch(JsonProcessingException | RuntimeException ignored){
            return source.get();
        }
        var result=source.get();
        try {
            redis.opsForValue().set(key,mapper.writeValueAsString(result),Duration.ofMinutes(10));
        } catch(JsonProcessingException | RuntimeException ignored){
            return result;
        }
        return result;
    }
}
