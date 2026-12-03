package org.imprime.ai.api.http.request.user;

import org.imprime.ai.api.http.request.address.RegisterAddressRequest;
import org.imprime.ai.api.http.request.company.RegisterCompanyRequest;
import org.imprime.ai.api.model.enums.DocumentType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RegisterUserRequestValidationTest {

    private static RegisterAddressRequest validAddress() {
        return new RegisterAddressRequest(
                "01310-100",
                "Bela Vista",
                "São Paulo",
                "SP",
                "Brasil",
                "Av. Paulista, 1106",
                null,
                -23.56,
                -46.65
        );
    }

    private static RegisterUserRequest userRequest(LocalDate birthDate) {
        return userRequest(birthDate, "valid-verification-token");
    }

    private static RegisterUserRequest userRequest(LocalDate birthDate, String emailVerificationToken) {
        return new RegisterUserRequest(
                "Lucas",
                "Amorim",
                "lucas@imprime.ai",
                "Senha@123",
                "Senha@123",
                DocumentType.CPF,
                "52998224725",
                "11987654321",
                birthDate,
                validAddress(),
                false,
                null,
                null,
                true,
                "v1",
                true,
                "v1",
                emailVerificationToken
        );
    }

    @Test
    void requiresEmailVerificationToken() {
        LocalDate validBirthDate = LocalDate.of(1995, 5, 15);
        assertEquals(
                MessageCd.REGISTRATION_EMAIL_VERIFICATION_REQUIRED,
                userRequest(validBirthDate, null).getInvalidReason()
        );
        assertEquals(
                MessageCd.REGISTRATION_EMAIL_VERIFICATION_REQUIRED,
                userRequest(validBirthDate, "   ").getInvalidReason()
        );
    }

    private static RegisterCompanyRequest companyRequest(BigDecimal monthlyIncome) {
        return new RegisterCompanyRequest(
                "Lab 3D",
                DocumentType.CNPJ,
                "11222333000181",
                validAddress(),
                null,
                null,
                true,
                false,
                1,
                null,
                false,
                false,
                false,
                false,
                null,
                null,
                monthlyIncome
        );
    }

    @Test
    void validatesUserBirthDate() {
        assertNull(userRequest(LocalDate.of(1995, 5, 15)).getInvalidReason());
        assertEquals(MessageCd.MISSING_USER_BIRTH_DATE, userRequest(null).getInvalidReason());
        assertEquals(MessageCd.INVALID_USER_BIRTH_DATE, userRequest(LocalDate.now()).getInvalidReason());
        assertEquals(MessageCd.INVALID_USER_BIRTH_DATE, userRequest(LocalDate.now().plusDays(1)).getInvalidReason());
        assertEquals(MessageCd.INVALID_USER_BIRTH_DATE, userRequest(LocalDate.of(1899, 12, 31)).getInvalidReason());
        assertNull(userRequest(LocalDate.of(1900, 1, 1)).getInvalidReason());
    }

    @Test
    void validatesCompanyMonthlyIncome() {
        assertNull(companyRequest(new BigDecimal("5000.00")).getInvalidReason());
        assertNull(companyRequest(new BigDecimal("0.01")).getInvalidReason());
        assertNull(companyRequest(new BigDecimal("999999999999.99")).getInvalidReason());

        assertEquals(MessageCd.MISSING_COMPANY_MONTHLY_INCOME, companyRequest(null).getInvalidReason());
        assertEquals(MessageCd.INVALID_COMPANY_MONTHLY_INCOME, companyRequest(BigDecimal.ZERO).getInvalidReason());
        assertEquals(MessageCd.INVALID_COMPANY_MONTHLY_INCOME, companyRequest(new BigDecimal("-100")).getInvalidReason());
        assertEquals(MessageCd.INVALID_COMPANY_MONTHLY_INCOME, companyRequest(new BigDecimal("100.555")).getInvalidReason());
        assertEquals(MessageCd.INVALID_COMPANY_MONTHLY_INCOME, companyRequest(new BigDecimal("1000000000000.00")).getInvalidReason());
    }
}
