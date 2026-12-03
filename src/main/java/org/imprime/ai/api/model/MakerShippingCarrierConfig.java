package org.imprime.ai.api.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.imprime.ai.api.model.base.Auditable;

@Getter
@Setter
@Entity
@Table(name = "MAKER_SHIPPING_CARRIER_CONFIG")
public class MakerShippingCarrierConfig extends Auditable {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "MAKER_SHIPPING_CARRIER_CONFIG_ID", nullable = false)
    private Long id;

    @Column(name = "COMPANY_ID", nullable = false)
    private Long companyId;

    @Column(name = "CARRIER_COMPANY_ID", nullable = false)
    private Integer carrierCompanyId;

    @Column(name = "CARRIER_NAME", nullable = false, length = 120)
    private String carrierName;

    @Column(name = "ENABLED", nullable = false)
    private Boolean enabled = Boolean.FALSE;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ENABLED_SERVICE_IDS", nullable = false, columnDefinition = "jsonb")
    private String enabledServiceIdsJson = "[]";

    @Column(name = "AGENCY_ID")
    private Integer agencyId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "AGENCY_SNAPSHOT", columnDefinition = "jsonb")
    private String agencySnapshotJson;
}
