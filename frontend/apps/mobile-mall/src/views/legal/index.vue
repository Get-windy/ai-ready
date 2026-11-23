<script setup lang="ts">
/**
 * 静态协议页（用户协议 / 隐私政策）。
 *
 * 登录页原先的「用户协议」「隐私政策」是无跳转的 <span>，点了没有任何反应，
 * 属于假交互。这里用一个参数化页面同时承载两份文本，登录页改为 router-link 指向
 * `/legal?type=agreement|privacy`，链接真实可用。
 *
 * 说明：正文是产品层面的通用条款摘要，正式上线前应由法务替换为最终文本。
 */
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NavBar } from 'vant'

const route = useRoute()
const router = useRouter()

type LegalType = 'agreement' | 'privacy'

const DOCS: Record<LegalType, { title: string; sections: Array<{ heading: string; paragraphs: string[] }> }> = {
  agreement: {
    title: '用户协议',
    sections: [
      {
        heading: '一、服务说明',
        paragraphs: [
          '企智连商城为企业客户提供商品浏览、下单采购、售后与开票等服务。您在下单前应确认所填收货信息准确无误。'
        ]
      },
      {
        heading: '二、账号管理',
        paragraphs: [
          '账号仅限本人使用，请妥善保管登录凭证。因账号出借、泄露导致的损失由账号持有人承担。'
        ]
      },
      {
        heading: '三、订单与价格',
        paragraphs: [
          '商品价格以下单时页面展示为准；认证客户的专属价在认证通过后生效。',
          '订单提交后如遇库存不足或价格异常，商家可联系您协商调整或取消。'
        ]
      },
      {
        heading: '四、配送与签收',
        paragraphs: ['配送时效以订单页展示为准，签收前请核对商品数量与外观，异常请当场提出并保留凭证。']
      },
      {
        heading: '五、售后',
        paragraphs: ['生鲜类商品请在签收后尽快验收，发现质量问题可通过「申请售后」提交照片凭证。']
      }
    ]
  },
  privacy: {
    title: '隐私政策',
    sections: [
      {
        heading: '一、我们收集的信息',
        paragraphs: [
          '为完成注册、下单与配送，我们会收集您的手机号、收货地址与联系人信息；',
          '为保障账号安全，我们会记录登录时间与设备类型。'
        ]
      },
      {
        heading: '二、信息的使用',
        paragraphs: [
          '上述信息仅用于身份核验、订单履约、售后服务与必要的风控，不会用于与上述目的无关的场景。'
        ]
      },
      {
        heading: '三、信息的共享',
        paragraphs: [
          '仅在履约必需时向配送方提供收货信息；除法律法规要求外，不会向第三方出售您的个人信息。'
        ]
      },
      {
        heading: '四、您的权利',
        paragraphs: ['您可在「我的 - 个人信息」中查看与修改资料，或联系客服申请删除账号及相关数据。']
      },
      {
        heading: '五、联系方式',
        paragraphs: ['如对本政策有疑问，可通过应用内「消息 - 客服」与我们联系。']
      }
    ]
  }
}

const type = computed<LegalType>(() => (route.query.type === 'privacy' ? 'privacy' : 'agreement'))
const doc = computed(() => DOCS[type.value])

const goBack = () => {
  // 直接分享进来时没有上一页，退回登录页而不是退出应用
  if (window.history.length > 1) router.back()
  else router.replace('/login')
}
</script>

<template>
  <div class="legal-page">
    <NavBar :title="doc.title" left-arrow @click-left="goBack" />

    <div class="legal-body">
      <section v-for="section in doc.sections" :key="section.heading" class="legal-section">
        <h2>{{ section.heading }}</h2>
        <p v-for="(text, i) in section.paragraphs" :key="i">{{ text }}</p>
      </section>

      <p class="legal-updated">最近更新：2026-11</p>
    </div>
  </div>
</template>

<style lang="scss" scoped>
.legal-page {
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--surface-sunken);
}

.legal-body {
  padding: 16px;
}

.legal-section {
  margin-bottom: 16px;
  padding: 14px 16px;
  background: var(--surface);
  border-radius: var(--radius-lg, 14px);

  h2 {
    margin: 0 0 8px;
    font-size: 15px;
    font-weight: 650;
    color: var(--text-1);
  }

  p {
    margin: 0 0 6px;
    font-size: 14px;
    line-height: 1.7;
    color: var(--text-2);

    &:last-child {
      margin-bottom: 0;
    }
  }
}

.legal-updated {
  margin: 8px 4px 24px;
  font-size: 12px;
  color: var(--text-3);
  text-align: center;
}
</style>
