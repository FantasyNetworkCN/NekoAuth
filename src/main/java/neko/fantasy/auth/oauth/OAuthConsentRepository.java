package neko.fantasy.auth.oauth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface OAuthConsentRepository extends JpaRepository<OAuthConsent, Long> {

    Optional<OAuthConsent> findByUserIdAndClientId(Long userId, Long clientId);

    @Modifying
    @Query("delete from OAuthConsent c where c.user.id = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);
}
