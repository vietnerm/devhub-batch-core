package com.devhub.batch.api.GO.A4.GOA4_0200;

import com.devhub.batch.api.demo.DemoFlakeJob;

/**
 * Demo job theo đúng chuẩn package sản xuất: site → hệ thống → chức năng
 * suy trực tiếp từ package này (JobTaxonomy), không phụ thuộc tên task.
 * Logic kế thừa nguyên vẹn từ class demo gốc — nhắc tài liệu hay lỗi flake.
 */
public class DemoDocReminderJob extends DemoFlakeJob {
}
