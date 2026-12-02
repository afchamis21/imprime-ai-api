package org.imprime.ai.api.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.imprime.ai.api.model.base.Auditable;
import org.imprime.ai.api.model.enums.DocumentType;
import org.imprime.ai.api.model.enums.MakerApprovalStatus;
import org.imprime.ai.api.model.enums.PixKeyType;

import java.math.BigDecimal;
import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "COMPANY")
public class Company extends Auditable {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "COMPANY_ID", nullable = false)
    private Long id;

    @Column(name = "NAME", length = 100)
    private String name;

    @Column(name = "SLUG", nullable = false, unique = true, length = 180)
    private String slug;

    @Column(name = "HANDLE", length = 60)
    private String handle;

    @Column(name = "TAGLINE", length = 200)
    private String tagline;

    @Column(name = "BIO", columnDefinition = "text")
    private String bio;

    @Column(name = "SPECIALTY", length = 150)
    private String specialty;

    @Column(name = "SPECIALTY_CATEGORY", length = 80)
    private String specialtyCategory;

    @Column(name = "PRIMARY_PRINTER", length = 120)
    private String primaryPrinter;

    @Column(name = "PRIMARY_PRINTER_CATALOG_ID")
    private Long primaryPrinterCatalogId;

    @Column(name = "SUPPORTS_MULTICOLOR", nullable = false)
    private Boolean supportsMulticolor = Boolean.FALSE;

    @Column(name = "MAX_MULTICOLOR_SLOTS", nullable = false)
    private Integer maxMulticolorSlots = 1;

    @Column(name = "OFFERS_POST_PROCESSING", nullable = false)
    private Boolean offersPostProcessing = Boolean.FALSE;

    @Column(name = "OFFERS_PAINTING", nullable = false)
    private Boolean offersPainting = Boolean.FALSE;

    @Column(name = "OFFERS_CAD_MODELING", nullable = false)
    private Boolean offersCadModeling = Boolean.FALSE;

    @Column(name = "SUPPORTS_EXPRESS_ORDERS", nullable = false)
    private Boolean supportsExpressOrders = Boolean.FALSE;

    @Column(name = "MIN_LAYER_HEIGHT_MM", precision = 5, scale = 3)
    private BigDecimal minLayerHeightMm;

    @Column(name = "TECHNICAL_NOTES", length = 500)
    private String technicalNotes;

    @Column(name = "BASE_PRICE", precision = 10, scale = 2)
    private BigDecimal basePrice;

    @Column(name = "MIN_LEAD_TIME_DAYS", nullable = false)
    private Integer minLeadTimeDays = 2;

    @Column(name = "MAX_LEAD_TIME_DAYS", nullable = false)
    private Integer maxLeadTimeDays = 5;

    @Column(name = "RESPONSE_TIME_HOURS", nullable = false)
    private Integer responseTimeHours = 24;

    @Column(name = "MIN_ORDER_VALUE", nullable = false, precision = 10, scale = 2)
    private BigDecimal minOrderValue = BigDecimal.ZERO;

    @Column(name = "AVATAR_URL", length = 1000)
    private String avatarUrl;

    @Column(name = "COVER_URL", length = 1000)
    private String coverUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "CAPABILITIES", columnDefinition = "jsonb")
    private String capabilitiesJson = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "MATERIALS", columnDefinition = "jsonb")
    private String materialsJson = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "TAGS", columnDefinition = "jsonb")
    private String tagsJson = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "SHIPPING_OPTIONS", columnDefinition = "jsonb")
    private String shippingOptionsJson = "[]";

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "SOCIAL_LINKS", columnDefinition = "jsonb")
    private String socialLinksJson = "{}";

    @Column(name = "BADGE", length = 60)
    private String badge;

    @Column(name = "ONLINE", nullable = false)
    private Boolean online = Boolean.FALSE;

    @Column(name = "VERIFIED", nullable = false)
    private Boolean verified = Boolean.FALSE;

    @Column(name = "VACATION_MODE", nullable = false)
    private Boolean vacationMode = Boolean.FALSE;

    @Column(name = "VACATION_MESSAGE", length = 500)
    private String vacationMessage;

    @Column(name = "ACCEPTING_CUSTOM_QUOTES", nullable = false)
    private Boolean acceptingCustomQuotes = Boolean.TRUE;

    @Column(name = "PUBLIC_PORTFOLIO_ENABLED", nullable = false)
    private Boolean publicPortfolioEnabled = Boolean.TRUE;

    @Convert(converter = PixKeyType.Converter.class)
    @Column(name = "PIX_KEY_TYPE", length = 20)
    private PixKeyType pixKeyType;

    @Column(name = "PIX_KEY", length = 140)
    private String pixKey;

    /** Conta conectada Stripe (Connect Standard) usada nas Direct Charges do carrinho. */
    @Column(name = "STRIPE_ACCOUNT_ID", length = 64)
    private String stripeAccountId;

    @Column(name = "STRIPE_CHARGES_ENABLED", nullable = false)
    private Boolean stripeChargesEnabled = Boolean.FALSE;

    @Column(name = "STRIPE_PAYOUTS_ENABLED", nullable = false)
    private Boolean stripePayoutsEnabled = Boolean.FALSE;

    @Column(name = "STRIPE_ACCOUNT_SYNCED_AT")
    private java.time.Instant stripeAccountSyncedAt;

    /** Pausa manual de vendas (ex.: aplicada pelo admin por atraso recorrente de postagem). */
    @Column(name = "SALES_PAUSED_AT")
    private java.time.Instant salesPausedAt;

    @Column(name = "SALES_PAUSED_REASON", length = 300)
    private String salesPausedReason;

    @Column(name = "KWH_RATE", precision = 10, scale = 4)
    private BigDecimal kwhRate;

    @Column(name = "HOURLY_DEPRECIATION_RATE", precision = 10, scale = 2)
    private BigDecimal hourlyDepreciationRate;

    @Column(name = "RATING_AVG", nullable = false, precision = 3, scale = 2)
    private BigDecimal ratingAvg = BigDecimal.ZERO;

    @Column(name = "REVIEWS_COUNT", nullable = false)
    private Integer reviewsCount = 0;

    @Column(name = "PRINTS_DONE", nullable = false)
    private Integer printsDone = 0;

    @Column(name = "DOCUMENT", length = 20)
    private String document;

    @Column(name = "DOCUMENT_TYPE", nullable = false, length = 10)
    @Convert(converter = DocumentType.Converter.class)
    private DocumentType documentType;

    @Column(name = "ADDRESS_ID")
    private Long addressId;

    @Column(name = "OWNER_ID")
    private Long ownerId;

    @Convert(converter = MakerApprovalStatus.Converter.class)
    @Column(name = "APPROVAL_STATUS", nullable = false, length = 30)
    private MakerApprovalStatus approvalStatus = MakerApprovalStatus.APPROVED;

    @Column(name = "APPROVAL_REASON", columnDefinition = "text")
    private String approvalReason;

    @Column(name = "REVIEWED_BY_USER_ID")
    private Long reviewedByUserId;

    @Column(name = "REVIEWED_AT")
    private Instant reviewedAt;

    @Column(name = "ASAAS_ACCOUNT_ID")
    private String asaasAccountId;

    @Column(name = "ASAAS_WALLET_ID")
    private String asaasWalletId;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "ASAAS_API_KEY_ENCRYPTED")
    private String asaasApiKeyEncrypted;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "ASAAS_PIX_KEY_ENCRYPTED")
    private String asaasPixKeyEncrypted;

    @Column(name = "ASAAS_ONBOARDING_STARTED")
    private boolean asaasOnboardingStarted;


    @Column(name = "ASAAS_REGISTERED_AT")
    private Instant asaasRegisteredAt;

    @Column(name = "MONTHLY_INCOME", precision = 14, scale = 2)
    private BigDecimal monthlyIncome;

}
