package org.imprime.ai.api.http.request.payment;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Dados do titular da subconta. Campos já registrados no cadastro do maker (documento, nome,
 * contato, endereço, data de nascimento do titular PF e renda/faturamento mensal) podem ser
 * omitidos: o servidor usa os dados armazenados e ignora os enviados.
 */
public record SellerFinancialRegistration(
        @Size(max = 150) String name,
        @Size(max = 24) String document,
        @Email @Size(max = 150) String email,
        @Pattern(regexp = "[0-9 ()+.-]{10,20}") String phone,
        @Size(max = 150) String address,
        @Size(max = 20) String addressNumber,
        @Size(max = 100) String complement,
        @Size(max = 100) String neighborhood,
        @Pattern(regexp = "[0-9]{5}-?[0-9]{3}") String postalCode,
        @Past LocalDate birthDate,
        @Pattern(regexp = "MEI|LIMITED|INDIVIDUAL|ASSOCIATION") String companyType,
        @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2) BigDecimal monthlyIncome,
        @Size(max = 24) String pixKey
) {}
