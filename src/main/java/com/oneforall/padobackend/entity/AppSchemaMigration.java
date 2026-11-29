package com.oneforall.padobackend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "app_schema_migrations")
@Getter
@NoArgsConstructor
public class AppSchemaMigration {
    @Id
    @Column(length = 100)
    private String version;

    @Column(name = "applied_at", nullable = false, updatable = false)
    private Instant appliedAt;

    @Column(nullable = false, length = 1000)
    private String summary;

    public AppSchemaMigration(String version, Instant appliedAt, String summary) {
        this.version = version;
        this.appliedAt = appliedAt;
        this.summary = summary;
    }
}
