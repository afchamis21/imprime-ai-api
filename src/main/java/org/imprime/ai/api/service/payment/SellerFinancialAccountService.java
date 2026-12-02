package org.imprime.ai.api.service.payment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.payment.SellerFinancialRegistration;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.DocumentType;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.UserRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.imprime.ai.api.validator.CnpjValidator;
import org.imprime.ai.api.validator.CpfValidator;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
@RequiredArgsConstructor
public class SellerFinancialAccountService {
    private static final Pattern STREET_AND_NUMBER = Pattern.compile("^(.*\\S)\\s*,\\s*([^,]*\\S)$");
    private static final Pattern MOBILE_PHONE = Pattern.compile("[1-9]{2}9[0-9]{8}");
    private static final LocalDate MIN_BIRTH_DATE = LocalDate.of(1900, 1, 1);
    private static final BigDecimal MAX_MONTHLY_INCOME = new BigDecimal("999999999999.99");

    private final MakerCompanyResolver makers;
    private final CompanyRepository companies;
    private final PaymentProvider provider;
    private final PaymentSecretCipher cipher;
    private final AsaasProperties configuration;
    private final TransactionTemplate transactions;
    private final UserRepository users;
    private final AddressRepository addresses;

    /**
     * {@code holderType} e {@code knownFields} só são preenchidos antes do cadastro: indicam quais dados
     * o servidor já possui e que, portanto, não precisam ser informados novamente pelo maker.
     */
    public record FinancialStatus(boolean registered, boolean approved, String holderType, List<String> knownFields) {}

    /** Dados do titular já registrados no cadastro do usuário e da empresa; {@code null} quando ausentes ou inválidos. */
    record StoredHolder(String document, String name, String email, String phone, String address,
                        String addressNumber, String complement, String neighborhood, String postalCode,
                        LocalDate birthDate, BigDecimal monthlyIncome) {
        String holderType() {
            return document == null ? null : CpfValidator.isValid(document) ? "PF" : "PJ";
        }

        List<String> knownFields() {
            List<String> known = new ArrayList<>();
            if (document != null) known.addAll(List.of("document", "pixKey"));
            if (name != null) known.add("name");
            if (email != null) known.add("email");
            if (phone != null) known.add("phone");
            if (address != null) {
                known.addAll(List.of("address", "addressNumber", "complement", "neighborhood", "postalCode"));
            }
            if (birthDate != null) known.add("birthDate");
            if (monthlyIncome != null) known.add("monthlyIncome");
            return known;
        }
    }

    public FinancialStatus register(SellerFinancialRegistration request) {
        if (!configuration.isEnabled()) throw new ConflictException(MessageCd.CONFLICT);
        cipher.validateKey();
        Company maker = makers.requireActiveMakerCompany();
        // Dados já cadastrados prevalecem sobre os enviados: o titular não pode ser trocado por outro CPF/CNPJ.
        StoredHolder stored = storedHolder(maker);
        String document = stored.document() != null ? stored.document() : normalizeDocument(request.document());
        String pixKey = isBlank(request.pixKey()) ? document : normalizeDocument(request.pixKey());
        String name = pick(stored.name(), request.name());
        String email = pick(stored.email(), request.email());
        String phone = pick(stored.phone(), request.phone() == null ? null : request.phone().replaceAll("\\D", ""));
        boolean storedAddress = stored.address() != null;
        String address = storedAddress ? stored.address() : pick(null, request.address());
        String addressNumber = storedAddress ? stored.addressNumber() : pick(null, request.addressNumber());
        String complement = storedAddress ? stored.complement() : pick(null, request.complement());
        String neighborhood = storedAddress ? stored.neighborhood() : pick(null, request.neighborhood());
        String postalCode = storedAddress ? stored.postalCode()
                : pick(null, request.postalCode() == null ? null : request.postalCode().replace("-", ""));
        if (name == null || email == null || phone == null || address == null || addressNumber == null
                || neighborhood == null || postalCode == null) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        log.info("Cadastro Asaas da empresa {}: campos reaproveitados do cadastro={}, demais campos informados pelo maker",
                maker.getId(), stored.knownFields());
        boolean individual = CpfValidator.isValid(document);
        LocalDate birthDate = individual ? (stored.birthDate() != null ? stored.birthDate() : request.birthDate())
                : request.birthDate();
        BigDecimal monthlyIncome = stored.monthlyIncome() != null ? stored.monthlyIncome() : request.monthlyIncome();
        if (!document.matches("[0-9]+") || !document.equals(pixKey) || !isValidMonthlyIncome(monthlyIncome)
                || (individual ? !isValidBirthDate(birthDate) || request.companyType() != null
                               : !CnpjValidator.isValid(document) || birthDate != null || request.companyType() == null)) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        Long companyId = maker.getId();
        boolean create = Boolean.TRUE.equals(transactions.execute(tx -> {
            Company company = companies.findForUpdateById(companyId).orElseThrow();
            if (company.getAsaasAccountId() != null) return false;
            if (company.isAsaasOnboardingStarted()) throw new ConflictException(MessageCd.CONFLICT);
            company.setAsaasOnboardingStarted(true);
            return true;
        }));
        if (create) {
            var account = createAccount(companyId, new PaymentProvider.SellerData(
                    name, document, email, phone, address, addressNumber, complement, neighborhood,
                    postalCode, birthDate, request.companyType(), monthlyIncome));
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
        if (company.getAsaasAccountId() != null) {
            return new FinancialStatus(true, provider.sellerReady(account(company)), null, List.of());
        }
        StoredHolder stored = storedHolder(company);
        return new FinancialStatus(false, false, stored.holderType(), stored.knownFields());
    }

    StoredHolder storedHolder(Company company) {
        User owner = company.getOwnerId() == null ? ServiceContext.getUserOrThrow()
                : users.findById(company.getOwnerId()).orElse(null);
        String ownerDocument = owner == null ? "" : normalizeDocument(owner.getDocument());
        String ownerCpf = owner != null && owner.getDocumentType() == DocumentType.CPF
                && CpfValidator.isValid(ownerDocument) ? ownerDocument : null;

        String companyDocument = normalizeDocument(company.getDocument());
        boolean validCompanyDocument =
                company.getDocumentType() == DocumentType.CNPJ && CnpjValidator.isValid(companyDocument)
                || company.getDocumentType() == DocumentType.CPF && CpfValidator.isValid(companyDocument);
        String document = validCompanyDocument ? companyDocument : ownerCpf;

        // O nome só é conhecido quando o titular é o próprio usuário (mesmo CPF). Para CNPJ a razão social
        // pode diferir do nome do estúdio e continua sendo solicitada.
        String name = null;
        if (document != null && document.equals(ownerCpf)) {
            String fullName = (trimToEmpty(owner.getFirstName()) + " " + trimToEmpty(owner.getLastName())).trim();
            name = fullName.isEmpty() || fullName.length() > 150 ? null : fullName;
        }

        String email = owner == null || isBlank(owner.getEmail()) || owner.getEmail().trim().length() > 150
                || !owner.getEmail().contains("@") ? null : owner.getEmail().trim();

        String phone = owner == null || owner.getPhoneNumber() == null ? null
                : owner.getPhoneNumber().replaceAll("\\D", "");
        if (phone != null && phone.length() == 13 && phone.startsWith("55")) phone = phone.substring(2);
        if (phone != null && !MOBILE_PHONE.matcher(phone).matches()) phone = null;

        LocalDate birthDate = document != null && CpfValidator.isValid(document) && owner != null
                && isValidBirthDate(owner.getBirthDate()) ? owner.getBirthDate() : null;
        BigDecimal monthlyIncome = isValidMonthlyIncome(company.getMonthlyIncome())
                ? company.getMonthlyIncome() : null;

        StoredAddress address = storedAddress(company, owner);
        return address == null
                ? new StoredHolder(document, name, email, phone, null, null, null, null, null, birthDate, monthlyIncome)
                : new StoredHolder(document, name, email, phone, address.street(), address.number(),
                        address.complement(), address.neighborhood(), address.postalCode(), birthDate, monthlyIncome);
    }

    static boolean isValidBirthDate(LocalDate date) {
        return date != null && date.isBefore(LocalDate.now()) && !date.isBefore(MIN_BIRTH_DATE);
    }

    static boolean isValidMonthlyIncome(BigDecimal value) {
        return value != null
                && value.compareTo(BigDecimal.ZERO) > 0
                && value.compareTo(MAX_MONTHLY_INCOME) <= 0
                && value.stripTrailingZeros().scale() <= 2;
    }

    private record StoredAddress(String street, String number, String complement, String neighborhood, String postalCode) {}

    /**
     * Primeiro endereço completo entre o do estúdio e os do dono (principal, padrão e demais ativos).
     * O endereço só é reaproveitado por inteiro, para não misturar dados salvos com digitados.
     */
    private StoredAddress storedAddress(Company company, User owner) {
        List<Address> candidates = new ArrayList<>();
        if (company.getAddressId() != null) addresses.findById(company.getAddressId()).ifPresent(candidates::add);
        candidates.addAll(addresses.findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.COMPANY, company.getId(), StatusCd.ACTIVE));
        if (owner != null && owner.getId() != null) {
            if (owner.getPrimaryAddressId() != null) addresses.findById(owner.getPrimaryAddressId()).ifPresent(candidates::add);
            addresses.findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.USER, owner.getId(), StatusCd.ACTIVE).stream()
                    .sorted((a, b) -> Boolean.compare(Boolean.TRUE.equals(b.getDefaultAddress()), Boolean.TRUE.equals(a.getDefaultAddress())))
                    .forEach(candidates::add);
        }
        return candidates.stream()
                .filter(found -> StatusCd.ACTIVE.equals(found.getStatus()))
                .map(SellerFinancialAccountService::toStoredAddress)
                .filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
    }

    private static StoredAddress toStoredAddress(Address address) {
        // O cadastro grava "Logradouro, número", com o número em texto livre (ex.: "304", "SN", "123-A").
        Matcher line = STREET_AND_NUMBER.matcher(trimToEmpty(address.getAddressLine1()));
        String zip = address.getZipCode() == null ? "" : address.getZipCode().replaceAll("\\D", "");
        String district = trimToEmpty(address.getNeighborhood());
        if (!line.matches() || line.group(1).length() > 150 || line.group(2).length() > 20 || zip.length() != 8
                || district.isEmpty() || district.length() > 100) {
            return null;
        }
        String extra = trimToEmpty(address.getAddressLine2());
        // O Asaas aceita até 100 caracteres de complemento; o cadastro permite 255.
        String complement = extra.isEmpty() ? null : extra.length() > 100 ? extra.substring(0, 100).trim() : extra;
        return new StoredAddress(line.group(1), line.group(2), complement, district, zip);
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

    private static String pick(String stored, String requested) {
        if (stored != null) return stored;
        return isBlank(requested) ? null : requested.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
