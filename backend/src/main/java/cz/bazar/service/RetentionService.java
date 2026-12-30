package cz.bazar.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/** Vynucení retenčních pravidel (fotky/chat po prodeji, DAC7 archiv, staré transakce). */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetentionService {
  private final JdbcTemplate jdbc;
  private final Dac7ArchiveService archive;
  private final KycService kyc;
  private final AuditService audit;

  @Value("${app.retention.dac7-years:10}")
  int dac7Years;
  @Value("${app.retention.sale-content-days:90}")
  int saleContentDays;

  public record Result(int imagesDeleted, int conversationsDeleted, int archiveRowsDeleted,
                       int kycDeleted, int transactionsDeleted, int keysDestroyed) {}

  @Transactional
  public Result run(OffsetDateTime now) {
    int images = 0, conversations = 0;
    OffsetDateTime cutoff = now.minusDays(saleContentDays);

    var expiredListings = jdbc.queryForList("""
        select distinct t.listing_id from transactions t
        where t.status = 'completed' and t.completed_at < ?
          and not exists (select 1 from reports r where r.target_type = 'listing'
                          and r.target_id = t.listing_id and r.status = 'open')
        """, Long.class, cutoff);
    for (Long listingId : expiredListings) {
      images += jdbc.update("delete from listing_images where listing_id = ?", listingId);
    }

    var expiredConversations = jdbc.queryForList("""
        select distinct c.id from conversations c
        join transactions t on t.listing_id = c.listing_id
          and t.buyer_id = c.buyer_id and t.seller_id = c.seller_id
        where t.status = 'completed' and t.completed_at < ?
          and not exists (select 1 from reports r where r.target_type = 'chat'
                          and r.target_id = c.id and r.status = 'open')
        """, Long.class, cutoff);
    for (Long convId : expiredConversations) {
      jdbc.update("delete from messages where conversation_id = ?", convId);
      conversations += jdbc.update("delete from conversations where id = ?", convId);
    }

    int kycDeleted = kyc.purgeExpiredArchived(now);
    int archiveDeleted = archive.expireArchive(now);
    int keysDestroyed = archive.destroyUnreferencedArchiveKeys();

    // Po uplynutí DAC7 lhůty smazat i živé transakce a jejich reviews.
    OffsetDateTime txCutoff = LocalDate.of(now.getYear() - dac7Years, 1, 1)
        .atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
    jdbc.update("""
        delete from review_disputes d where d.review_id in (
          select rv.id from reviews rv join transactions t on t.id = rv.transaction_id
          where t.completed_at < ? and t.status in ('completed','withdrawn'))
        """, txCutoff);
    jdbc.update("""
        delete from reviews rv where rv.transaction_id in (
          select t.id from transactions t
          where t.completed_at < ? and t.status in ('completed','withdrawn'))
        """, txCutoff);
    int txDeleted = jdbc.update("""
        delete from transactions t
        where t.completed_at < ? and t.status in ('completed','withdrawn')
        """, txCutoff);

    audit.log(null, "RETENTION_RUN", "retention", null, "SCHEDULED",
        "images=" + images + ",conversations=" + conversations + ",archive=" + archiveDeleted
            + ",kyc=" + kycDeleted + ",transactions=" + txDeleted + ",destroyedKeys=" + keysDestroyed);
    log.info("Retention run: images={} conversations={} archive={} kyc={} transactions={} keys={}",
        images, conversations, archiveDeleted, kycDeleted, txDeleted, keysDestroyed);
    return new Result(images, conversations, archiveDeleted, kycDeleted, txDeleted, keysDestroyed);
  }
}
