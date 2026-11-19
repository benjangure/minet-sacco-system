package com.minet.sacco.repository;

import com.minet.sacco.entity.LoanOverpayment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LoanOverpaymentRepository extends JpaRepository<LoanOverpayment, Long> {
    List<LoanOverpayment> findByMemberIdOrderByIdDesc(Long memberId);

    /** Stops the same migration row being imported twice. */
    boolean existsByMemberIdAndSourceAndAmountAndReceivedDate(Long memberId, String source, java.math.BigDecimal amount, java.time.LocalDate receivedDate);
}
