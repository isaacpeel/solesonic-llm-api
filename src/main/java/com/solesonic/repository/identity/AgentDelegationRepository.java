package com.solesonic.repository.identity;

import com.solesonic.model.identity.AgentDelegation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentDelegationRepository extends JpaRepository<AgentDelegation, UUID> {

    Optional<AgentDelegation> findByUserIdAndAgentAndRevokedIsNull(UUID userId, String agent);

    List<AgentDelegation> findByUserIdAndRevokedIsNullOrderByAgent(UUID userId);

    @Modifying
    @Query("update AgentDelegation d set d.revoked = :now where d.userId = :userId and d.revoked is null")
    int revokeAll(@Param("userId") UUID userId, @Param("now") ZonedDateTime now);
}
