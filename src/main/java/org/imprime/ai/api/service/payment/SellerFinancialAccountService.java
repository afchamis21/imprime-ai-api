package org.imprime.ai.api.service.payment;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.http.request.payment.SellerFinancialRegistration;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.imprime.ai.api.validator.CnpjValidator;
import org.imprime.ai.api.validator.CpfValidator;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class SellerFinancialAccountService {
    private final MakerCompanyResolver makers;
    private final CompanyRepository companies;
    private final PaymentProvider provider;
    private final PaymentSecretCipher cipher;
    private final AsaasProperties configuration;
    private final TransactionTemplate transactions;

    public record FinancialStatus(boolean registered, boolean approved) {}

    public FinancialStatus register(SellerFinancialRegistration request) {
        if (!configuration.isEnabled()) throw new ConflictException(MessageCd.CONFLICT);
        cipher.validateKey();
        String document = normalizeDocument(request.document());
        boolean individual = CpfValidator.isValid(document);
        if (!document.matches("[0-9]+") || !document.equals(normalizeDocument(request.pixKey()))
                || (individual ? request.birthDate() == null || request.companyType() != null
                               : !CnpjValidator.isValid(document) || request.birthDate() != null || request.companyType() == null)) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        Long companyId = makers.requireActiveMakerCompany().getId();
        boolean create = Boolean.TRUE.equals(transactions.execute(tx -> {
            Company company = companies.findForUpdateById(companyId).orElseThrow();
            if (company.getAsaasAccountId() != null) return false;
            if (company.isAsaasOnboardingStarted()) throw new ConflictException(MessageCd.CONFLICT);
            company.setAsaasOnboardingStarted(true);
            return true;
        }));
        if (create) {
            var account = createAccount(companyId, new PaymentProvider.SellerData(
                    request.name(), document, request.email(), request.phone().replaceAll("\\D", ""),
                    request.address(), request.addressNumber(), request.complement(), request.neighborhood(),
                    request.postalCode().replace("-", ""), request.birthDate(), request.companyType(), request.monthlyIncome()));
            transactions.executeWithoutResult(tx -> {
                Company company = companies.findForUpdateById(companyId).orElseThrow();
                company.setAsaasAccountId(account.accountId());
                company.setAsaasRegisteredAt(Instant.now());
                company.setAsaasWalletId(account.walletId());
                company.setAsaasApiKeyEncrypted(cipher.encrypt(account.apiKey(), account.accountId()));
                company.setAsaasPixKeyEncrypted(cipher.encrypt(document, account.accountId()));
            });
        }
        Company registered = companies.findById(companyId).orElseThrow();
        provider.configureSellerEscrow(account(registered));
        return status();
    }

    private PaymentProvider.SellerSubaccount createAccount(Long companyId, PaymentProvider.SellerData seller) {
        try {
            return provider.createSellerSubaccount(seller);
        } catch (PaymentGatewayException ex) {
            if (ex.rejected()) {
                transactions.executeWithoutResult(tx -> companies.findForUpdateById(companyId)
                        .ifPresent(company -> company.setAsaasOnboardingStarted(false)));
            }
            throw ex;
        }
    }

    public FinancialStatus status() {
        Company company = makers.requireActiveMakerCompany();
        return company.getAsaasAccountId() == null ? new FinancialStatus(false, false)
                : new FinancialStatus(true, provider.sellerReady(account(company)));
    }

    public List<PaymentProvider.OnboardingDocument> documents() {
        return provider.onboardingDocuments(registeredAccount());
    }

    public void uploadDocument(String groupId, String type, MultipartFile file) {
        String extension = switch (file.getContentType() == null ? "" : file.getContentType()) {
            case "application/pdf" -> ".pdf";
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            default -> throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        };
        if (file.isEmpty() || file.getSize() > 10L * 1024 * 1024) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        try {
            provider.uploadOnboardingDocument(registeredAccount(), groupId, type,
                    file.getBytes(), "documento" + extension, file.getContentType());
        } catch (IOException ex) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
    }

    private PaymentProvider.SellerSubaccount registeredAccount() {
        Company company = makers.requireActiveMakerCompany();
        if (company.getAsaasAccountId() == null || company.getAsaasRegisteredAt() == null
                || company.getAsaasRegisteredAt().plusSeconds(15).isAfter(Instant.now())) {
            throw new ConflictException(MessageCd.CONFLICT);
        }
        return account(company);
    }

    PaymentProvider.SellerSubaccount account(Company company) {
        return new PaymentProvider.SellerSubaccount(company.getAsaasAccountId(), company.getAsaasWalletId(),
                cipher.decrypt(company.getAsaasApiKeyEncrypted(), company.getAsaasAccountId()));
    }

    String pixKey(Company company) {
        return cipher.decrypt(company.getAsaasPixKeyEncrypted(), company.getAsaasAccountId());
    }

    static String normalizeDocument(String document) {
        return document == null ? "" : document.replaceAll("[. /-]", "");
    }
}
