package cn.ledgerflow;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Configuration
class Demo implements WebMvcConfigurer {
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/demo/*.csv").addResourceLocations("classpath:/demo/");
    }
    @Bean @ConditionalOnProperty(name="ledger.seed",havingValue="true")
    ApplicationRunner seed(Ledger ledger,Security security){
        return args->{
            if(security.key()==null) throw new IllegalStateException("真实环境禁止自动导入演示数据");
            if(ledger.scope("M01",false).rev()<2){
                for(String name:List.of("local","channel_1"))
                    ledger.ingest(name.equals("local")?"LOCAL":"CHANNEL",
                        new ClassPathResource("demo/"+name+".csv").getContentAsString(StandardCharsets.UTF_8),"demo");
            }
            for(String id:List.of("M01","M02")){
                var scope=ledger.scope(id,false);
                if(scope.completed()==0 && scope.rev()>0) ledger.enqueue(id);
            }
        };
    }
}
