package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.http.request.payment.SellerFinancialRegistration;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.DocumentType;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.UserRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SellerFinancialAccountServiceTest {
    private static final String CPF = "52998224725";
    private static final String OTHER_CPF = "11144477735";
    private static final String CNPJ = "11222333000181";

    private final MakerCompanyResolver makers = mock(MakerCompanyResolver.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final PaymentProvider provider = mock(PaymentProvider.class);
    private final PaymentSecretCipher cipher = mock(PaymentSecretCipher.class);
    private final AsaasProperties configuration = mock(AsaasProperties.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AddressRepository addresses = mock(AddressRepository.class);
    private SellerFinancialAccountService service;
    private Company company;
    private User owner;

    @BeforeEach
    void setUp() {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new SellerFinancialAccountService(makers, companies, provider, cipher, configuration,
                new TransactionTemplate(manager), users, addresses);

        owner = new User();
        owner.setId(7L);
        owner.setFirstName("Ana");
        owner.setLastName("Souza");
        owner.setDocumentType(DocumentType.CPF);
        owner.setDocument("529.982.247-25");
        owner.setEmail("ana@example.com");
        owner.setPhoneNumber("(11) 98765-4321");

        Address address = new Address();
        address.setId(3L);
        address.setStatus(StatusCd.ACTIVE);
        address.setAddressLine1("Av. Paulista, 1106");
        address.setAddressLine2("Andar 7");
        address.setNeighborhood("Bela Vista");
        address.setZipCode("01310-100");

        company = new Company();
        company.setId(1L);
        company.setOwnerId(7L);
        company.setDocumentType(DocumentType.CPF);
        company.setDocument(CPF);
        company.setAddressId(3L);

        when(makers.requireActiveMakerCompany()).thenReturn(company);
        when(users.findById(7L)).thenReturn(Optional.of(owner));
        when(addresses.findById(3L)).thenReturn(Optional.of(address));
        when(configuration.isEnabled()).thenReturn(true);
        when(companies.findForUpdateById(1L)).thenReturn(Optional.of(company));
        when(companies.findById(1L)).thenReturn(Optional.of(company));
        when(provider.createSellerSubaccount(any()))
                .thenReturn(new PaymentProvider.SellerSubaccount("acc", "wallet", "key"));
    }

    @Test
    void statusListsEveryFieldAlreadyRegisteredForIndividualMaker() {
        var status = service.status();

        assertEquals("PF", status.holderType());
        assertEquals(List.of("document", "pixKey", "name", "email", "phone", "address", "addressNumber",
                "complement", "neighborhood", "postalCode"), status.knownFields());
    }

    @Test
    void companyWithCnpjStillAsksForLegalName() {
        company.setDocumentType(DocumentType.CNPJ);
        company.setDocument(CNPJ);

        var status = service.status();

        assertEquals("PJ", status.holderType());
        assertFalse(status.knownFields().contains("name"));
        assertTrue(status.knownFields().contains("document"));
    }

    @Test
    void addressWithoutSeparableNumberIsRequestedAgain() {
        addresses.findById(3L).orElseThrow().setAddressLine1("Rua sem numero");

        assertFalse(service.status().knownFields().contains("address"));
    }

    @Test
    void acceptsFreeTextNumberAsTypedAtSignup() {
        addresses.findById(3L).orElseThrow().setAddressLine1("Rua das Flores, Bloco B, SN");
        assertTrue(service.status().knownFields().contains("address"));

        addresses.findById(3L).orElseThrow().setAddressLine1("Rodovia SP-55, Km 12-A");
        assertTrue(service.status().knownFields().contains("addressNumber"));
    }

    @Test
    void fallsBackToOwnerAddressWhenStudioAddressIsIncomplete() {
        addresses.findById(3L).orElseThrow().setNeighborhood(null);
        Address home = new Address();
        home.setId(9L);
        home.setStatus(StatusCd.ACTIVE);
        home.setDefaultAddress(true);
        home.setAddressLine1("Rua Augusta, 304");
        home.setAddressLine2("x".repeat(180));
        home.setNeighborhood("Consolação");
        home.setZipCode("01305000");
        when(addresses.findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.USER, 7L, StatusCd.ACTIVE))
                .thenReturn(List.of(home));

        service.register(new SellerFinancialRegistration(null, null, null, null, null, null, null, null, null,
                LocalDate.of(1990, 1, 1), null, new BigDecimal("5000"), null));

        var captor = ArgumentCaptor.forClass(PaymentProvider.SellerData.class);
        verify(provider).createSellerSubaccount(captor.capture());
        assertEquals("Rua Augusta", captor.getValue().address());
        assertEquals("304", captor.getValue().addressNumber());
        assertEquals("Consolação", captor.getValue().neighborhood());
        assertEquals(100, captor.getValue().complement().length());
    }

    @Test
    void registerUsesStoredDataAndIgnoresSubmittedDocument() {
        var request = new SellerFinancialRegistration(null, OTHER_CPF, null, null, null, null, null, null, null,
                LocalDate.of(1990, 1, 1), null, new BigDecimal("5000"), null);

        service.register(request);

        var captor = ArgumentCaptor.forClass(PaymentProvider.SellerData.class);
        verify(provider).createSellerSubaccount(captor.capture());
        var seller = captor.getValue();
        assertEquals(CPF, seller.document());
        assertEquals("Ana Souza", seller.name());
        assertEquals("ana@example.com", seller.email());
        assertEquals("11987654321", seller.phone());
        assertEquals("Av. Paulista", seller.address());
        assertEquals("1106", seller.addressNumber());
        assertEquals("Andar 7", seller.complement());
        assertEquals("01310100", seller.postalCode());
    }

    @Test
    void registerRejectsMissingDataThatIsNotStored() {
        owner.setPhoneNumber("1133334444");
        var request = new SellerFinancialRegistration(null, null, null, null, null, null, null, null, null,
                LocalDate.of(1990, 1, 1), null, new BigDecimal("5000"), null);

        assertThrows(BadRequestException.class, () -> service.register(request));
        verify(provider, never()).createSellerSubaccount(any());
    }

    @Test
    void statusListsBirthDateAndMonthlyIncomeForIndividualMakerWhenStored() {
        owner.setBirthDate(LocalDate.of(1992, 5, 20));
        company.setMonthlyIncome(new BigDecimal("6500.00"));

        var status = service.status();

        assertEquals("PF", status.holderType());
        assertTrue(status.knownFields().contains("birthDate"));
        assertTrue(status.knownFields().contains("monthlyIncome"));
    }

    @Test
    void statusListsMonthlyIncomeButNeverBirthDateForCompanyWithCnpj() {
        owner.setBirthDate(LocalDate.of(1992, 5, 20));
        company.setDocumentType(DocumentType.CNPJ);
        company.setDocument(CNPJ);
        company.setMonthlyIncome(new BigDecimal("25000.00"));

        var status = service.status();

        assertEquals("PJ", status.holderType());
        assertFalse(status.knownFields().contains("birthDate"));
        assertTrue(status.knownFields().contains("monthlyIncome"));
    }

    @Test
    void registerReusesStoredBirthDateAndMonthlyIncomeWhenOmittedFromRequest() {
        owner.setBirthDate(LocalDate.of(1992, 5, 20));
        company.setMonthlyIncome(new BigDecimal("6500.00"));

        var request = new SellerFinancialRegistration(null, null, null, null, null, null, null, null, null,
                null, null, null, null);

        service.register(request);

        var captor = ArgumentCaptor.forClass(PaymentProvider.SellerData.class);
        verify(provider).createSellerSubaccount(captor.capture());
        assertEquals(LocalDate.of(1992, 5, 20), captor.getValue().birthDate());
        assertEquals(new BigDecimal("6500.00"), captor.getValue().monthlyIncome());
    }

    @Test
    void registerRejectsMissingMonthlyIncomeAndMissingIndividualBirthDate() {
        var missingIncome = new SellerFinancialRegistration(null, null, null, null, null, null, null, null, null,
                LocalDate.of(1990, 1, 1), null, null, null);
        assertThrows(BadRequestException.class, () -> service.register(missingIncome));

        var missingBirthDate = new SellerFinancialRegistration(null, null, null, null, null, null, null, null, null,
                null, null, new BigDecimal("5000"), null);
        assertThrows(BadRequestException.class, () -> service.register(missingBirthDate));

        verify(provider, never()).createSellerSubaccount(any());
    }
}
