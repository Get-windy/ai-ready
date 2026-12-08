/**
 * 按需引入的 ECharts 入口。
 *
 * <p>本文件只注册项目实际用到的图表与组件（bar / line / pie / funnel + 常见交互组件），
 * 替代 `import * as echarts from 'echarts'` 的全量包（全量约 1MB，会进多个 chunk）。</p>
 *
 * <p>用法：保持原来的命名空间写法即可 ——
 * <code>import * as echarts from '@/utils/echarts'</code>，
 * 然后 `echarts.init(...)` / `echarts.graphic.LinearGradient` / `echarts.ECharts` 都不变。</p>
 *
 * <p>新增图表类型时，在这里补充对应的 `*Chart` 与组件注册，不要在页面里再引入全量包。</p>
 */
import * as echarts from 'echarts/core'
import { BarChart, FunnelChart, LineChart, PieChart } from 'echarts/charts'
import {
  DataZoomComponent,
  DatasetComponent,
  GraphicComponent,
  GridComponent,
  LegendComponent,
  MarkLineComponent,
  MarkPointComponent,
  TitleComponent,
  ToolboxComponent,
  TooltipComponent,
  TransformComponent,
  VisualMapComponent,
} from 'echarts/components'
import { LabelLayout, UniversalTransition } from 'echarts/features'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([
  BarChart,
  FunnelChart,
  LineChart,
  PieChart,
  GridComponent,
  TooltipComponent,
  LegendComponent,
  TitleComponent,
  DatasetComponent,
  TransformComponent,
  DataZoomComponent,
  VisualMapComponent,
  ToolboxComponent,
  MarkLineComponent,
  MarkPointComponent,
  GraphicComponent,
  LabelLayout,
  UniversalTransition,
  CanvasRenderer,
])

export default echarts
export * from 'echarts/core'
