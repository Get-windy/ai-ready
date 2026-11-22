package cn.aiedge.assistant.mapper;

import cn.aiedge.assistant.entity.Conversation;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 对话记录数据访问层
 * 提供对话记录数据的 CRUD 操作
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Mapper
public interface ConversationMapper extends BaseMapper<Conversation> {

    /**
     * 按会话 ID 查询最近 N 条消息（租户条件由多租户拦截器自动注入）。
     */
    @Select("SELECT * FROM assistant_conversation"
            + " WHERE session_id = #{sessionId}"
            + " ORDER BY create_time DESC, id DESC"
            + " LIMIT #{limit}")
    List<Conversation> selectBySessionId(@Param("sessionId") String sessionId, @Param("limit") Integer limit);

    /**
     * 按会话 ID 删除消息（租户条件由多租户拦截器自动注入）。
     */
    @Delete("DELETE FROM assistant_conversation WHERE session_id = #{sessionId}")
    int deleteBySessionId(@Param("sessionId") String sessionId);
}
