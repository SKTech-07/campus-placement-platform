package edu.campus.placement.common;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.time.Clock;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

// Run outside Spring Security so a refused request also produces one audit event.
@Component
@Order(-110)
public class ResumeDownloadAudit extends OncePerRequestFilter {
    private static final Pattern ROUTE=Pattern.compile("/api/resumes/([0-9]+)/download");
    private final Clock clock;

    public ResumeDownloadAudit(Clock clock) { this.clock=clock; }

    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)
            throws IOException,ServletException {
        var match=ROUTE.matcher(request.getServletPath());
        if (!request.getMethod().equals("GET") || !match.matches()) {
            chain.doFilter(request,response);
            return;
        }
        boolean done=false;
        try {
            chain.doFilter(request,response);
            done=Boolean.TRUE.equals(request.getAttribute("resumeDelivered"));
        } finally {
            String outcome=done ? "SUCCESS" : response.getStatus()>=500 || response.getStatus()<400 ? "FAILED" : "REFUSED";
            LoggerFactory.getLogger("audit.resume").info(
                    "audit=true event=RESUME_DOWNLOAD outcome={} actorId={} role={} resumeId={} applicationId={} time={} requestId={}",
                    outcome,request.getAttribute("resumeActor"),request.getAttribute("resumeRole"),match.group(1),
                    request.getAttribute("resumeApplication"),clock.instant(),ApiErrors.requestId(request));
        }
    }
}
