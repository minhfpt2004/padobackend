package com.oneforall.padobackend.repository;

import com.oneforall.padobackend.entity.AppSchemaMigration;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AppSchemaMigrationRepository extends JpaRepository<AppSchemaMigration, String> {
}
