package cn.ledgerflow;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import java.util.List;
import java.util.UUID;

@Configuration
class Security {
    private final String demoKey;
    Security(@Value("${ledger.demo}") boolean demo,@Value("${spring.datasource.url}") String url,
             @Value("${server.address}") String address){
        if(demo && (!address.equals("127.0.0.1") || !url.startsWith("jdbc:h2:")))
            throw new IllegalStateException("演示环境仅支持本机 H2");
        demoKey=demo?UUID.randomUUID().toString():null;
    }
    String key(){return demoKey;}
    @Bean UserDetailsService users(Environment env){
        var encoder=new BCryptPasswordEncoder();
        var accounts=List.of("admin","M01","M02").stream().map(name->{
            String secret=demoKey==null?env.getRequiredProperty("LEDGER_"+name.toUpperCase()+"_PASSWORD"):demoKey;
            if(secret.length()<12 || secret.length()>64 || !secret.matches("[!-~]+"))
                throw new IllegalStateException("请设置 12 至 64 位可打印 ASCII 密码，不含空格");
            return User.withUsername(name).password("{bcrypt}"+encoder.encode(secret)).roles(name.equals("admin")?"ADMIN":"MERCHANT").build();
        }).toList();
        return new InMemoryUserDetailsManager(accounts);
    }
    @Bean SecurityFilterChain filter(HttpSecurity http) throws Exception{
        var csrf=new CookieCsrfTokenRepository();
        return http.sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(s->s.csrfTokenRepository(csrf))
                .headers(h->h.contentSecurityPolicy(c->c.policyDirectives("default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'")))
                .authorizeHttpRequests(a->a.requestMatchers("/","/index.html","/app.js","/app.css","/api/access","/demo/*.csv","/error").permitAll().anyRequest().authenticated())
                .httpBasic(b->b.authenticationEntryPoint((req,res,e)->res.setStatus(401)))
                .exceptionHandling(b->b.authenticationEntryPoint((req,res,e)->res.setStatus(401)))
                .build();
    }
}
