package cn.aiedge.erp.delivery.dto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.MutablePropertyValues;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.format.support.FormattingConversionService;
import org.springframework.web.bind.WebDataBinder;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * DeliveryRouteQueryDTO 参数绑定测试
 *
 * 覆盖线上 400 的真实场景：前端传 createTimeStart=2026-11-17 11:05:53（空格分隔，非 ISO），
 * Spring 默认只认 ISO 带 T 的格式，因此字段上必须有 @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss")。
 * 本测试走 WebDataBinder + FormattingConversionService，真实校验「字段注解生效」这一行为。
 */
class DeliveryRouteQueryDTOBindingTest {

    /**
     * 用与 Spring MVC 一致的方式构造 binder：@DateTimeFormat 等字段注解由
     * FormattingConversionService 在绑定该属性时读取（BeanWrapper 借助 AnnotationFormatterFactory）。
     */
    private static WebDataBinder newBinder(DeliveryRouteQueryDTO target) {
        FormattingConversionService conversionService = new DefaultFormattingConversionService(true);
        WebDataBinder binder = new WebDataBinder(target);
        binder.setConversionService(conversionService);
        return binder;
    }

    @Test
    @DisplayName("createTimeStart/End 支持 yyyy-MM-dd HH:mm:ss（非 ISO）")
    void shouldBindCreateTimeRangeWithSpaceSeparatedFormat() {
        DeliveryRouteQueryDTO dto = new DeliveryRouteQueryDTO();
        WebDataBinder binder = newBinder(dto);

        binder.bind(new MutablePropertyValues(java.util.Map.of(
                "createTimeStart", "2026-11-17 11:05:53",
                "createTimeEnd", "2026-11-23 11:05:53"
        )));

        // 绑定过程不允许有字段级错误（线上 400 正是这里产生了 typeMismatch）
        assertNull(binder.getBindingResult().getFieldError("createTimeStart"),
                "createTimeStart 绑定失败: " + binder.getBindingResult().getFieldErrors());
        assertNull(binder.getBindingResult().getFieldError("createTimeEnd"),
                "createTimeEnd 绑定失败: " + binder.getBindingResult().getFieldErrors());

        assertEquals(LocalDateTime.of(2026, 11, 17, 11, 5, 53), dto.getCreateTimeStart());
        assertEquals(LocalDateTime.of(2026, 11, 23, 11, 5, 53), dto.getCreateTimeEnd());
    }

    @Test
    @DisplayName("planDateStart/End 支持 yyyy-MM-dd")
    void shouldBindPlanDateRangeWithDateOnlyFormat() {
        DeliveryRouteQueryDTO dto = new DeliveryRouteQueryDTO();
        WebDataBinder binder = newBinder(dto);

        binder.bind(new MutablePropertyValues(java.util.Map.of(
                "planDateStart", "2026-11-17",
                "planDateEnd", "2026-11-23"
        )));

        assertNull(binder.getBindingResult().getFieldError("planDateStart"));
        assertNull(binder.getBindingResult().getFieldError("planDateEnd"));

        assertEquals(LocalDate.of(2026, 11, 17), dto.getPlanDateStart());
        assertEquals(LocalDate.of(2026, 11, 23), dto.getPlanDateEnd());
    }

    @Test
    @DisplayName("真实请求全参数组合可整体绑定（复现线上 URL 参数）")
    void shouldBindFullRealWorldParameterSet() {
        DeliveryRouteQueryDTO dto = new DeliveryRouteQueryDTO();
        WebDataBinder binder = newBinder(dto);

        binder.bind(new MutablePropertyValues(java.util.Map.of(
                "pageNum", "1",
                "pageSize", "20",
                "planDateStart", "2026-11-17",
                "planDateEnd", "2026-11-23",
                "createTimeStart", "2026-11-17 11:05:53",
                "createTimeEnd", "2026-11-23 11:05:53",
                "showCancelled", "0"
        )));

        assertEquals(1, dto.getPageNum());
        assertEquals(20, dto.getPageSize());
        assertEquals(0, dto.getShowCancelled());
        assertEquals(LocalDate.of(2026, 11, 17), dto.getPlanDateStart());
        assertEquals(LocalDateTime.of(2026, 11, 23, 11, 5, 53), dto.getCreateTimeEnd());
        assertNull(binder.getBindingResult().getFieldError("createTimeEnd"));
    }
}
