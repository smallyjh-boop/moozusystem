package cn.iocoder.yudao.framework.store.config;

import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.exceptions.PersistenceException;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

import java.sql.SQLException;

/**
 * 启动时预热 MyBatis 的异常翻译器，修复冷启动死锁。
 *
 * MyBatisExceptionTranslator 在第一次翻译 SQL 异常时才在一把锁内初始化 SQLErrorCodeSQLExceptionTranslator，
 * 初始化要从连接池再借一个连接读数据库元数据。服务刚启动时若大量并发事务同时撞唯一键（如同一包房并发开台），
 * 持有事务连接的线程都在等这把锁，持锁线程却借不到连接（池已被它们占满）→ 互等到 maxWait 超时（60 秒）。
 * 在连接池空闲时（应用就绪）先触发一次翻译即可避免。见 docs/HANDOVER.md。
 */
@Slf4j
public class MybatisExceptionTranslatorWarmup {

    private final ObjectProvider<SqlSessionTemplate> templates;

    public MybatisExceptionTranslatorWarmup(ObjectProvider<SqlSessionTemplate> templates) {
        this.templates = templates;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmup() {
        templates.orderedStream().forEach(template -> {
            try {
                template.getPersistenceExceptionTranslator().translateExceptionIfPossible(
                        new PersistenceException(new SQLException("exception translator warmup", "23000", 1062)));
                log.info("[warmup][MyBatis 异常翻译器已预热]");
            } catch (RuntimeException e) {
                log.warn("[warmup][MyBatis 异常翻译器预热失败]", e);
            }
        });
    }

}
