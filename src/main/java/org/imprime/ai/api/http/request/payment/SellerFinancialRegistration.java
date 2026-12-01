package org.imprime.ai.api.http.request.payment;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;

public record SellerFinancialRegistration(
        @NotBlank @Size(max = 150) String name,
        @NotBlank @Size(max = 24) String document,
        @NotBlank @Email @Size(max = 150) String email,
        @NotBlank @Pattern(regexp = "[0-9 ()+.-]{10,20}") String phone,
        @NotBlank @Size(max = 150) String address,
        @NotBlank @Size(max = 20) String addressNumber,
        @Size(max = 100) String complement,
        @NotBlank @Size(max = 100) String neighborhood,
        @NotBlank @Pattern(regexp = "[0-9]{5}-?[0-9]{3}") String postalCode,
        @Past LocalDate birthDate,
        @Pattern(regexp = "MEI|LIMITED|INDIVIDUAL|ASSOCIATION") String companyType,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2) BigDecimal monthlyIncome,
        @NotBlank @Size(max = 24) String pixKey
) {}
