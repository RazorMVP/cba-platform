package com.cba.cob;

import com.cba.account.Account;
import com.cba.account.AccountRepository;
import com.cba.account.AccountStatus;
import com.cba.account.interest.SavingsInterestService;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.DepositAccountTermRepository;
import com.cba.account.term.TermDepositService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.batch.item.ItemWriter;
import org.springframework.batch.item.data.RepositoryItemReader;
import org.springframework.batch.item.data.builder.RepositoryItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Spring Batch job for deposit interest, nightly in the CoB.
 *
 * <p>Savings (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, W1a): every ACTIVE, FROZEN or DORMANT account
 * accrues the night's interest on its closing balance to Interest Payable (GL 2003) through
 * {@link SavingsInterestService#accrueThrough}; on the last day of the product's posting period (W5a) what has accrued
 * is credited to the balance and withholding tax is taken. Until W the job credited each night's interest to the
 * balance, gross. If an account has no GL mapping the chunk rolls back and the job fails — interest is never owed or
 * credited without its ledger entry. Paging is safe: the job changes balances, never status.
 *
 * <p>Term deposits (PR 3a) earn no savings interest: a second step accrues each running term's interest at its
 * booked rate to Interest Payable (GL 2003) — owed, not credited, until maturity (IFRS 9 §4.2.1) — through
 * {@link TermDepositService#accrueThrough}, which posts only what wasn't accrued yet, so a rerun posts nothing.
 */
@Configuration
@RequiredArgsConstructor
@Slf4j
public class InterestAccrualJob {

    private final AccountRepository accountRepository;
    private final SavingsInterestService savingsInterestService;
    private final DepositAccountTermRepository termRepository;
    private final TermDepositService termDepositService;

    @Bean("interestAccrualBatchJob")
    public Job interestAccrualJob(JobRepository jobRepository,
                                   Step interestAccrualStep,
                                   Step termDepositAccrualStep) {
        return new JobBuilder("interestAccrualJob", jobRepository)
                .start(interestAccrualStep)
                .next(termDepositAccrualStep)
                .build();
    }

    @Bean
    public Step termDepositAccrualStep(JobRepository jobRepository,
                                       PlatformTransactionManager transactionManager) {
        return new StepBuilder("termDepositAccrualStep", jobRepository)
                .<DepositAccountTerm, DepositAccountTerm>chunk(100, transactionManager)
                .reader(activeTermReader())
                .writer(termAccrualWriter(null))
                .build();
    }

    @Bean
    @StepScope
    public RepositoryItemReader<DepositAccountTerm> activeTermReader() {
        return new RepositoryItemReaderBuilder<DepositAccountTerm>()
                .name("activeTermReader")
                .repository(termRepository)
                .methodName("findByStatus")
                .arguments(DepositAccountTerm.Status.ACTIVE)
                .sorts(Map.of("id", Sort.Direction.ASC))
                .pageSize(100)
                .build();
    }

    @Bean
    @StepScope
    public ItemWriter<DepositAccountTerm> termAccrualWriter(
            @Value("#{jobParameters['" + CobJobDefinition.BUSINESS_DATE + "']}") String businessDateParam) {
        LocalDate businessDate = CobJobDefinition.businessDate(businessDateParam);
        return terms -> {
            int posted = 0;
            for (DepositAccountTerm term : terms) {
                if (termDepositService.accrueThrough(term, businessDate).signum() != 0) posted++;
            }
            log.info("Term deposit accrual: {} of {} terms posted for {}", posted, terms.size(), businessDate);
        };
    }

    @Bean
    public Step interestAccrualStep(JobRepository jobRepository,
                                    PlatformTransactionManager transactionManager) {
        return new StepBuilder("interestAccrualStep", jobRepository)
                .<Account, Account>chunk(100, transactionManager)
                .reader(activeAccountReader())
                .processor(accrualProcessor())
                .writer(accrualWriter(null))
                .build();
    }

    @Bean
    @StepScope
    public RepositoryItemReader<Account> activeAccountReader() {
        return new RepositoryItemReaderBuilder<Account>()
                .name("activeAccountReader")
                .repository(accountRepository)
                .methodName("findByStatusIn")
                .arguments(List.of(List.of(AccountStatus.ACTIVE, AccountStatus.FROZEN, AccountStatus.DORMANT)))
                .sorts(Map.of("id", Sort.Direction.ASC))
                .pageSize(100)
                .build();
    }

    /** Savings-type accounts only: a term deposit's interest accrues at its booked rate in the next step (PR 3a). */
    @Bean
    public ItemProcessor<Account, Account> accrualProcessor() {
        return account -> SavingsInterestService.earnsSavingsInterest(account) ? account : null;
    }

    @Bean
    @StepScope
    public ItemWriter<Account> accrualWriter(
            @Value("#{jobParameters['" + CobJobDefinition.BUSINESS_DATE + "']}") String businessDateParam) {
        LocalDate businessDate = CobJobDefinition.businessDate(businessDateParam);
        return accounts -> {
            int accrued = 0;
            int credited = 0;
            for (Account account : accounts) {
                if (savingsInterestService.accrueThrough(account, businessDate).signum() > 0) accrued++;
                if (SavingsInterestService.isPeriodEnd(SavingsInterestService.postingPeriod(account.getProduct()), businessDate)
                        && savingsInterestService.credit(account, businessDate, businessDate.toString()).interest().signum() > 0) {
                    credited++;
                }
            }
            log.info("Savings interest: {} accrued, {} credited of {} accounts for {}",
                    accrued, credited, accounts.size(), businessDate);
        };
    }
}
