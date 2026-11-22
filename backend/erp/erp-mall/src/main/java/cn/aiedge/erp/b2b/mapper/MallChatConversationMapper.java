package cn.aiedge.erp.b2b.mapper;

import cn.aiedge.erp.b2b.model.MallChatConversation;
import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MallChatConversationMapper extends BaseMapper<MallChatConversation> {

    /**
     * 并发首条消息时安全创建会话：唯一键冲突直接忽略。
     *
     * <p>{@code tenantLine = "true"} 忽略租户插件：本语句自带 tenant_id，
     * 且 {@code ON CONFLICT} 语法不需要插件再改写成 WHERE。</p>
     */
    @InterceptorIgnore(tenantLine = "true")
    @Insert("INSERT INTO mall_chat_conversation "
            + "(id, tenant_id, buyer_id, party_id, buyer_name, status, buyer_unread, staff_unread, created_at, updated_at) "
            + "VALUES (#{id}, #{tenantId}, #{buyerId}, #{partyId}, #{buyerName}, #{status}, 0, 0, #{createdAt}, #{updatedAt}) "
            + "ON CONFLICT (tenant_id, buyer_id) DO NOTHING")
    int insertIfAbsent(MallChatConversation conversation);
}
