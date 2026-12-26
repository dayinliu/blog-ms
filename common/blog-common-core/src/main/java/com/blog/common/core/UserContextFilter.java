package com.blog.common.core;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 把网关身份头写入 UserContext 的过滤器；auto-configuration 自动注册。 */
public class UserContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            UserContext.set(UserContext.from(request));
            chain.doFilter(request, response);
        } finally {
            UserContext.clear();
        }
    }
}
