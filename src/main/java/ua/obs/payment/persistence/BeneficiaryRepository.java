package ua.obs.payment.persistence;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import ua.obs.payment.domain.PaymentType;
public interface BeneficiaryRepository extends JpaRepository<BeneficiaryEntity, UUID> {
    @Query("select b from BeneficiaryEntity b where b.id=:id and b.clientId=:client and b.deletedAt is null")
    Optional<BeneficiaryEntity> find(@Param("client") UUID clientId, @Param("id") UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select b from BeneficiaryEntity b where b.id=:id and b.clientId=:client and b.deletedAt is null")
    Optional<BeneficiaryEntity> lock(@Param("client") UUID clientId, @Param("id") UUID id);
    @Query("select count(b)>0 from BeneficiaryEntity b where b.clientId=:client and b.account=:account and b.bic=:bic and b.taxId=:taxId and b.deletedAt is null and (:except is null or b.id<>:except)")
    boolean taken(@Param("client") UUID clientId, @Param("account") String account, @Param("bic") String bic, @Param("taxId") String taxId, @Param("except") UUID except);
    @Query("select b from BeneficiaryEntity b where b.clientId=:client and b.deletedAt is null and (:type is null or b.type=:type) and b.searchText like :pattern escape '!' "
            + "order by b.lastUsedAt desc nulls last, b.id desc")
    Slice<BeneficiaryEntity> search(@Param("client") UUID clientId, @Param("type") PaymentType type, @Param("pattern") String pattern, Pageable pageable);
    @Query("select b from BeneficiaryEntity b where b.clientId=:client and b.type=:type and b.account in :accounts and b.deletedAt is null")
    List<BeneficiaryEntity> findByAccounts(@Param("client") UUID clientId, @Param("type") PaymentType type, @Param("accounts") Collection<String> accounts);
    /** Never overwrites requisites a person saved; returns 1 when the recipient was unknown. */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "INSERT INTO payment.beneficiaries(client_id,type,account,bic,tax_id,details,search_text,source,created_by,created_at,updated_by,updated_at) "
            + "VALUES(:client,:type,:account,:bic,:taxId,cast(:details as jsonb),:search,'PAYMENT',:user,:now,:user,:now) "
            + "ON CONFLICT (client_id,account,bic,tax_id) WHERE deleted_at IS NULL DO NOTHING")
    int remember(@Param("client") UUID clientId, @Param("type") String type, @Param("account") String account, @Param("bic") String bic, @Param("taxId") String taxId,
            @Param("details") String details, @Param("search") String search, @Param("user") UUID user, @Param("now") Instant now);
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE payment.beneficiaries SET use_count=use_count+1,last_used_at=:now WHERE client_id=:client AND account=:account AND bic=:bic AND tax_id=:taxId AND deleted_at IS NULL")
    void used(@Param("client") UUID clientId, @Param("account") String account, @Param("bic") String bic, @Param("taxId") String taxId, @Param("now") Instant now);
}
