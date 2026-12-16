package edu.campus.placement.auth;

import java.util.Optional;
import org.springframework.data.jpa.repository.*;

interface Accounts extends JpaRepository<Account, Long> {
    Optional<Account> findByEmail(String email);
    boolean existsByRole(Account.Role role);
    @Query(value="SELECT * FROM users WHERE id=:id FOR UPDATE",nativeQuery=true)
    Optional<Account> lockById(long id);
}
