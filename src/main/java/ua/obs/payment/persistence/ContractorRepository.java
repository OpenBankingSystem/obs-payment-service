package ua.obs.payment.persistence;

import jakarta.persistence.LockModeType;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface ContractorRepository extends JpaRepository<ContractorEntity, UUID> {
    @Query("select c from ContractorEntity c where c.id in :ids and c.clientId=:client and c.deletedAt is null")
    List<ContractorEntity> find(@Param("client") UUID clientId, @Param("ids") Collection<UUID> ids);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select c from ContractorEntity c where c.id=:id and c.clientId=:client and c.deletedAt is null")
    Optional<ContractorEntity> lock(@Param("client") UUID clientId, @Param("id") UUID id);
    @Query("select c from ContractorEntity c where c.clientId=:client and c.taxId in :taxIds and c.deletedAt is null")
    List<ContractorEntity> findByTaxIds(@Param("client") UUID clientId, @Param("taxIds") Collection<String> taxIds);
    @Query("select c from ContractorEntity c where c.clientId=:client and c.deletedAt is null and c.searchText like :pattern escape '!' order by c.id desc")
    Slice<ContractorEntity> search(@Param("client") UUID clientId, @Param("pattern") String pattern, Pageable pageable);
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "INSERT INTO payment.contractor_history(contractor_id,revision,operation,user_id,details,occurred_at) "
            + "SELECT contractor_id,revision,:operation,updated_by,details,updated_at FROM payment.contractors WHERE contractor_id=:id")
    void record(@Param("id") UUID id, @Param("operation") String operation);
}
