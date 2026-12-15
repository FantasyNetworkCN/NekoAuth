package neko.fantasy.auth.repository;

import jakarta.persistence.LockModeType;
import neko.fantasy.auth.domain.Role;
import neko.fantasy.auth.domain.User;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    Optional<User> findByPhone(String phone);

    java.util.List<User> findAllByRole(Role role);

    Page<User> findAllByRole(Role role, Pageable pageable);

    Page<User> findAllByRoleIn(Collection<Role> roles, Pageable pageable);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    boolean existsByPhone(String phone);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            select u from User u
            where lower(u.username) like lower(concat('%', :query, '%'))
               or lower(u.email) like lower(concat('%', :query, '%'))
               or u.phone like concat('%', :query, '%')
               or lower(u.displayName) like lower(concat('%', :query, '%'))
            """)
    Page<User> search(@Param("query") String query, Pageable pageable);

    @Query("""
            select u from User u
            where u.role = :role
              and (
                   lower(u.username) like lower(concat('%', :query, '%'))
                or lower(u.email) like lower(concat('%', :query, '%'))
                or u.phone like concat('%', :query, '%')
                or lower(u.displayName) like lower(concat('%', :query, '%'))
              )
            """)
    Page<User> searchByRole(@Param("query") String query, @Param("role") Role role, Pageable pageable);

    @Query("""
            select u from User u
            where u.role in :roles
              and (
                   lower(u.username) like lower(concat('%', :query, '%'))
                or lower(u.email) like lower(concat('%', :query, '%'))
                or u.phone like concat('%', :query, '%')
                or lower(u.displayName) like lower(concat('%', :query, '%'))
              )
            """)
    Page<User> searchByRoles(@Param("query") String query, @Param("roles") Collection<Role> roles,
                             Pageable pageable);

    @Query("""
            select u.id from User u
            where u.deletionScheduledAt is not null and u.deletionScheduledAt <= :now
            order by u.deletionScheduledAt asc
            """)
    List<Long> findDueDeletionIds(@Param("now") Instant now, Pageable pageable);
}
