package edu.campus.placement.core;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;

@Entity @Table(name="departments")
class Department {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    String code;
    String name;
    boolean active=true;
    protected Department() {}
    Department(String code,String name) { this.code=code; this.name=name; }
    @Schema(name="DepartmentView")
    record View(long id,String code,String name,boolean active) {}
    View view() { return new View(id,code,name,active); }
}

interface Departments extends JpaRepository<Department,Long> {
    Page<Department> findByActiveTrue(Pageable pageable);
}
