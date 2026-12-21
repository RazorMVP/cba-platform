package com.cba.cob;

import com.cba.account.term.DepositAccountTermRepository;
import com.cba.account.term.TermMaturityService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Close-of-Business term deposit maturity (GL posting PR 3b): every ACTIVE term whose maturity date is on or before
 * the business date is matured by {@link TermMaturityService} — interest paid, withholding tax taken, the maturity
 * instruction applied. One deposit per transaction; a deposit that fails is logged, the others still mature, and the
 * run then fails so the CoB screen shows it. A term the night's run missed matures on the next run.
 */
@Configuration
@RequiredArgsConstructor
@Slf4j
public class TermDepositMaturityJob {

    private final DepositAccountTermRepository termRepository;
    private final TermMaturityService termMaturityService;

    @Bean("termDepositMaturityBatchJob")
    public Job termDepositMaturityJob(JobRepository jobRepository, Step termDepositMaturityStep) {
        return new JobBuilder("termDepositMaturityJob", jobRepository)
                .start(termDepositMaturityStep)
                .build();
    }

    @Bean
    public Step termDepositMaturityStep(JobRepository jobRepository, Tasklet termDepositMaturityTasklet,
                                        PlatformTransactionManager transactionManager) {
        return new StepBuilder("termDepositMaturityStep", jobRepository)
                .tasklet(termDepositMaturityTasklet, transactionManager)
                .build();
    }

    @Bean
    @StepScope
    public Tasklet termDepositMaturityTasklet(
            @Value("#{jobParameters['" + CobJobDefinition.BUSINESS_DATE + "']}") String businessDateParam) {
        LocalDate businessDate = CobJobDefinition.businessDate(businessDateParam);
        return (contribution, chunkContext) -> {
            List<UUID> termIds = termRepository.findIdsDueForMaturity(businessDate);
            int failed = 0;
            int heldInstead = 0;
            for (UUID id : termIds) {
                try {
                    TermMaturityService.Outcome outcome = termMaturityService.mature(id, businessDate);
                    if (outcome.matured()) contribution.incrementWriteCount(1);
                    if (outcome.fallbackReason() != null) heldInstead++;
                } catch (RuntimeException e) {
                    failed++;
                    log.error("Term deposit maturity failed for term {} on {}: {}", id, businessDate, e.getMessage());
                }
            }
            log.info("Term deposit maturity for {}: {} due, {} held instead of their instruction, {} failed",
                    businessDate, termIds.size(), heldInstead, failed);
            if (failed > 0) {
                throw new IllegalStateException(failed + " of " + termIds.size()
                        + " term deposits failed to mature on " + businessDate);
            }
            return RepeatStatus.FINISHED;
        };
    }
}
