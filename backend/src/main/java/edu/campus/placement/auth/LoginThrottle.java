package edu.campus.placement.auth;

import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import edu.campus.placement.common.ApiFailure;
import org.springframework.http.HttpStatus;

@Component
class LoginThrottle {
    private final Map<String,Deque<Long>> attempts = new HashMap<>(), failures = new HashMap<>();
    private final Map<String,Integer> inFlight=new HashMap<>();
    private final int maxFailures, ipMax;
    private final long window;
    private final Clock clock;
    LoginThrottle(@Value("${LOGIN_MAX_FAILURES:5}") int maxFailures,
                  @Value("${LOGIN_WINDOW_SECONDS:900}") int seconds,
                  @Value("${LOGIN_IP_PER_MINUTE:30}") int ipMax, Clock clock) {
        if (maxFailures<1 || seconds<1 || ipMax<1) throw new IllegalArgumentException("Invalid login limits");
        this.maxFailures=maxFailures; this.ipMax=ipMax; this.window=seconds; this.clock=clock;
    }
    private long now() { return clock.instant().getEpochSecond(); }
    private void expire(Deque<Long> times,long seconds) {
        while (!times.isEmpty() && times.peekFirst() <= now()-seconds) times.removeFirst();
    }
    synchronized void check(String ip,String email,jakarta.servlet.http.HttpServletResponse response) {
        var address = attempts.computeIfAbsent(ip,k->new ArrayDeque<>());
        expire(address,60);
        if (address.size()>=ipMax) limit(response,address.peekFirst()+60-now());
        address.addLast(now());
        String key=ip+"|"+email;
        var pair=failures.computeIfAbsent(key,k->new ArrayDeque<>());
        expire(pair,window);
        if (pair.size()>=maxFailures) limit(response,pair.peekFirst()+window-now());
        int pending=inFlight.getOrDefault(key,0);
        if (pair.size()+pending>=maxFailures) limit(response,1);
        inFlight.put(key,pending+1);
    }
    synchronized void finished(String ip,String email) {
        inFlight.computeIfPresent(ip+"|"+email,(key,count)->count==1?null:count-1);
    }
    private void limit(jakarta.servlet.http.HttpServletResponse response,long seconds) {
        response.setHeader("Retry-After", Long.toString(Math.max(1,seconds)));
        throw new ApiFailure(HttpStatus.TOO_MANY_REQUESTS,"TOO_MANY_REQUESTS","Try again later");
    }
    synchronized void failed(String ip,String email) {
        failures.computeIfAbsent(ip+"|"+email,k->new ArrayDeque<>()).addLast(now());
    }
    synchronized void succeeded(String ip,String email) { failures.remove(ip+"|"+email); }
    @Scheduled(fixedDelay=60000)
    synchronized void cleanup() {
        attempts.values().removeIf(q->{ expire(q,60); return q.isEmpty(); });
        failures.values().removeIf(q->{ expire(q,window); return q.isEmpty(); });
    }
}
