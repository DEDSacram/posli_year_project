package cz.bazar.repository;

import cz.bazar.domain.SellerTaxProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface SellerTaxProfileRepository extends JpaRepository<SellerTaxProfile, Long> {
  /** Obchodníci čekající na rozhodnutí (bez dokladu nelze rozhodnout). */
  @Query("select p from SellerTaxProfile p join cz.bazar.domain.User u on u.id = p.userId "
      + "where u.sellerType = 'trader' and exists (select 1 from cz.bazar.domain.KycDocument k where k.userId = p.userId and k.status = 'live') and u.deletedAt is null "
      + "and p.verificationStatus = 'pending' order by p.updatedAt asc")
  List<SellerTaxProfile> findPendingTraderVerifications();
}