package cn.aiedge.erp.b2b.service;

import cn.aiedge.erp.b2b.dto.MallMessageVO;
import cn.aiedge.erp.b2b.dto.PageResult;

/**
 * 商城买家消息。
 *
 * <p>所有面向买家的读写都只使用「当前登录会话」解析出的租户 + 买家，
 * 不接受调用方传入 buyerId，避免越权读/改他人消息。</p>
 */
public interface MallBuyerMessageService {

    /**
     * 分页查询当前买家的消息（按创建时间倒序）。
     *
     * @param pageNum    页码，从 1 开始
     * @param pageSize   每页条数
     * @param unreadOnly 是否只看未读
     */
    PageResult<MallMessageVO> listMessages(int pageNum, int pageSize, boolean unreadOnly);

    /** 当前买家的未读消息数 */
    long unreadCount();

    /** 把当前买家的一条消息标记为已读；消息不存在或不属于当前买家时报 404 */
    void markRead(Long id);

    /** 把当前买家的全部未读消息标记为已读，返回更新条数 */
    int markAllRead();

    /**
     * 写入一条买家消息（内部调用，供订单/客服回复等服务使用）。
     *
     * @param tenantId 归属租户
     * @param buyerId  买家 = shop_user.id
     * @return 新消息 ID（{@code mall_buyer_message.id}）
     */
    Long send(Long tenantId, Long buyerId, String type, String title, String content,
              Long businessId, String businessNo);
}
