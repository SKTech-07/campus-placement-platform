package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import java.util.*;
import org.springframework.data.domain.*;

record Pages<T>(List<T> content,int page,int size,long totalElements,int totalPages) {
    static <T> Pages<T> of(Page<T> p) {
        return new Pages<>(p.getContent(),p.getNumber(),p.getSize(),p.getTotalElements(),p.getTotalPages());
    }
    static Pageable request(int page,int size,String sort,String... fields) {
        if (page<0 || size<1 || size>100) throw ApiFailure.invalid("page","Use page >= 0 and size 1–100");
        String[] parts=sort.split(",",-1);
        if (parts.length>2 || !List.of(fields).contains(parts[0])) throw ApiFailure.invalid("sort","Unsupported sort field");
        Sort.Direction direction=Sort.Direction.ASC;
        if (parts.length==2) direction=Sort.Direction.fromOptionalString(parts[1]).orElseThrow(()->ApiFailure.invalid("sort","Use asc or desc"));
        Sort order=Sort.by(direction,parts[0]);
        if (!parts[0].equals("id")) order=order.and(Sort.by("id"));
        return PageRequest.of(page,size,order);
    }
}
