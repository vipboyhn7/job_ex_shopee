package vn.affiliate.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication
class AdminSecurity {
    @Bean
    InMemoryUserDetailsManager users(Settings settings) {
        var password = settings.required("ADMIN_PASSWORD");
        if (password.length() < 12) throw new IllegalArgumentException("ADMIN_PASSWORD cần ít nhất 12 ký tự.");
        return new InMemoryUserDetailsManager(User.withUsername(settings.get("ADMIN_USER", "admin"))
            .password("{bcrypt}" + new BCryptPasswordEncoder().encode(password)).roles("ADMIN").build());
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(auth -> auth.requestMatchers("/app.css", "/webjars/**", "/login").permitAll()
                .anyRequest().hasRole("ADMIN"))
            .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/", true))
            .logout(out -> out.logoutSuccessUrl("/login?logout")).build();
    }
}
