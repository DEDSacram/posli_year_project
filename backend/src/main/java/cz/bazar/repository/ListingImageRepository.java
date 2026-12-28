package cz.bazar.repository;

import cz.bazar.domain.ListingImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface ListingImageRepository extends JpaRepository<ListingImage, Long> {
  List<ListingImage> findByListingIdOrderBySortOrderAscIdAsc(Long listingId);

  /**
   * Stejný dávkový dotaz, ale jen metadata — bez sloupců s bajty fotek.
   * `IS NOT NULL` se vyhodnotí v DB bez načtení value, takže hasThumb/hasMedium
   * jsou zadarmo.
   */
  @Query("""
      select i.listingId as listingId, i.id as id, i.mime as mime, i.sortOrder as sortOrder,
             case when i.thumbData is not null then true else false end as hasThumb,
             case when i.mediumData is not null then true else false end as hasMedium,
             i.width as width, i.height as height
      from ListingImage i
      where i.listingId in :ids
      order by i.listingId asc, i.sortOrder asc, i.id asc
      """)
  List<ImageMeta> findMetaByListingIdIn(@Param("ids") java.util.Collection<Long> listingIds);
}
