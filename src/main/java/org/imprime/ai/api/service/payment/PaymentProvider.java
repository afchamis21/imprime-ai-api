package org.imprime.ai.api.service.payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface PaymentProvider {

    record SellerData(String name, String document, String email, String phone, String address,
                      String addressNumber, String complement, String neighborhood, String postalCode,
                      LocalDate birthDate, String companyType, BigDecimal monthlyIncome) {}

    record SellerSubaccount(String accountId, String walletId, String apiKey) {
        @Override public String toString() {
            return "SellerSubaccount[accountId=" + accountId + "]";
        }
    }

    record OrderData(String reference, String buyerName, String buyerEmail, String buyerDocument,
                     String walletId, CheckoutPricingCalculator.PaymentMethod method, long totalCents,
                     long sellerNetCents, LocalDate dueDate, String orderGuid) {}

    enum PaymentState { PENDING, CONFIRMED, RECEIVED, REFUND_PENDING, REFUNDED, BLOCKED, CANCELLED }

    record OnboardingDocument(String id, String type, String status, String description, boolean externalSubmissionRequired) {}
    record PixCode(String payload, String encodedImage, String expiresAt) {}
    record Payment(String id, String reference, long amountCents, String url, PaymentState state, PixCode pix) {}
    record WebhookEvent(String eventId, Payment payment, Transfer transfer, boolean refundDenied) {}
    enum TransferState { PROCESSING, PAID, FAILED }
    record Transfer(String id, String reference, long amountCents, TransferState state) {}

    SellerSubaccount createSellerSubaccount(SellerData sellerData);
    void configureSellerEscrow(SellerSubaccount subaccount);
    boolean sellerReady(SellerSubaccount subaccount);
    List<OnboardingDocument> onboardingDocuments(SellerSubaccount subaccount);
    void uploadOnboardingDocument(SellerSubaccount subaccount, String groupId, String type,
                                  byte[] contents, String filename, String contentType);
    Payment createPayment(OrderData orderData);
    Payment findPayment(String reference);
    Payment getPayment(String paymentId);
    void cancelPayment(String paymentId);
    PaymentState refundPayment(String paymentId, Long amountCents);
    boolean releasePaymentGuarantee(SellerSubaccount subaccount, String paymentId, long expectedCents);
    Transfer releaseSellerPayout(SellerSubaccount subaccount, long amountCents, String pixKey, String idempotencyKey);
    Transfer getTransfer(SellerSubaccount subaccount, String transferId);
    WebhookEvent parseWebhookEvent(String token, String body);
}
