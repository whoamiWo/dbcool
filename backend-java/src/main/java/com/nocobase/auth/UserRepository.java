package com.nocobase.auth;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<UserEntity, UUID> {
    /** @deprecated 全局查询，跨租户可能同名；同步/登录路径请使用租户内查询。 */
    @Deprecated
    Optional<UserEntity> findByUsername(String username);
    Optional<UserEntity> findByTenantIdAndUsername(String tenantId, String username);
    Optional<UserEntity> findByTenantIdAndEmail(String tenantId, String email);
    Optional<UserEntity> findByTenantIdAndExternalSourceAndExternalId(
            String tenantId, String externalSource, String externalId);
    Optional<UserEntity> findByEmail(String email);
    Optional<UserEntity> findByIdAndTenantId(UUID id, String tenantId);
    /** PHASE95: 数据库层按租户过滤，取代 listAll 全表扫描后内存过滤。 */
    List<UserEntity> findByTenantIdOrderByCreatedAtDesc(String tenantId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE UserEntity u
               SET u.failedLoginAttempts = CASE WHEN u.failedLoginAttempts >= :maxAttempts - 1
                                                THEN 0 ELSE u.failedLoginAttempts + 1 END,
                   u.lockedUntil = CASE WHEN u.failedLoginAttempts >= :maxAttempts - 1
                                        THEN :lockedUntil ELSE u.lockedUntil END
             WHERE u.id = :userId
            """)
    int recordLoginFailure(@Param("userId") UUID userId,
                           @Param("maxAttempts") int maxAttempts,
                           @Param("lockedUntil") java.time.Instant lockedUntil);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE UserEntity u SET u.failedLoginAttempts = 0, u.lockedUntil = NULL WHERE u.id = :userId")
    int resetLoginFailures(@Param("userId") UUID userId);
}
