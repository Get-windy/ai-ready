package cn.aiedge.integration.crypto;

import cn.aiedge.integration.mapper.SyncDataSourceConfigMapper;
import cn.aiedge.integration.model.SyncDataSourceConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 启动时把**存量明文**的外链同步口令加密落库（一次性、幂等）。
 *
 * <p>为什么需要它：口令加密只发生在"保存配置"这条写入路径上（见 {@link SyncCredCipher}），
 * 而改造前落库的那些明文不会被任何后续操作碰到 —— 不主动迁移，它们就会一直以明文躺着，
 * 与"口令不得明文存取"的要求不符（2026-10-15 实测 dev 库即是一条明文）。</p>
 *
 * <p>幂等且并发安全：只挑没有 {@code enc:v1:} 前缀的行；替换时带
 * {@code AND source_password = 原值} 的乐观条件，多实例同时启动也只有一个能改成功。</p>
 *
 * <p>失败不阻断启动：迁移只是"把已存在的明文收口"，做不完不该让整个服务起不来 ——
 * 记 error 日志，下次启动继续。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SyncCredPlaintextMigrator implements ApplicationRunner {

    private final SyncDataSourceConfigMapper configMapper;

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (!SyncCredCipher.isKeyConfigured()) {
                // 正常不会走到（密钥缺失时会自动生成）；留着是为了不把异常吞成"静默明文"
                log.warn("外链同步口令密钥未就绪，跳过明文迁移");
                return;
            }
            List<SyncDataSourceConfig> plaintext = configMapper.selectPlaintextCredentials();
            if (plaintext.isEmpty()) {
                return;
            }
            int migrated = 0;
            for (SyncDataSourceConfig row : plaintext) {
                String plain = row.getSourcePassword();
                String enc = SyncCredCipher.encrypt(plain);
                if (enc == null || enc.equals(plain)) {
                    continue;
                }
                migrated += configMapper.updateCredentialCiphertext(row.getId(), plain, enc);
            }
            if (migrated > 0) {
                log.warn("外链同步口令明文迁移：{} 条已改为密文（本次扫描 {} 条）", migrated, plaintext.size());
            }
        } catch (Exception e) {
            log.error("外链同步口令明文迁移失败（不阻断启动，下次启动重试）", e);
        }
    }
}
