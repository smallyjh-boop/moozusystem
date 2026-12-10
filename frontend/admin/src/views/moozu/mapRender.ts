import Konva from 'konva'
import type { MapElement } from '@/api/moozu'

// 楼层地图 Konva 渲染（房态地图视图只读、地图编辑器可拖动共用）

export const ELEMENT_TYPES: Record<string, { label: string; fill: string }> = {
  ROOM: { label: '包房', fill: '#ffffff' },
  CORRIDOR: { label: '走廊', fill: '#eef0f4' },
  ELEVATOR: { label: '电梯', fill: '#a0cfff' },
  STAIRS: { label: '楼梯', fill: '#c8c9cc' },
  FRONT_DESK: { label: '前台', fill: '#f3d19e' },
  BAR: { label: '吧台', fill: '#fab6b6' },
  RESTROOM: { label: '洗手间', fill: '#b3e19d' },
  EXIT: { label: '出口', fill: '#fbc4c4' },
  LANDMARK: { label: '地标', fill: '#d4c4fb' }
}

export interface RenderOptions {
  /** 包房编号 → 填充色（房态着色）；不传用元素类型默认色 */
  roomFill?: (roomId: string) => string | undefined
  /** 包房编号 → 额外一行文字（如状态、时长） */
  roomSubtitle?: (roomId: string) => string | undefined
  /** 包房编号 → 是否闪烁 */
  roomBlink?: (roomId: string) => boolean
  onElementClick?: (el: MapElement) => void
  draggable?: boolean
  onDragEnd?: (el: MapElement, x: number, y: number) => void
  selectedId?: string
  /** 只读视图里隐藏仅员工元素 */
  hideStaffOnly?: boolean
}

export interface RenderResult {
  /** 闪烁的节点（调用方定时切换透明度） */
  blinkNodes: Konva.Node[]
}

/** 在 layer 上画一张楼层地图（会先清空 layer） */
export const renderFloorMap = (
  layer: Konva.Layer,
  canvas: { width: number; height: number },
  elements: MapElement[],
  options: RenderOptions = {}
): RenderResult => {
  layer.destroyChildren()
  const blinkNodes: Konva.Node[] = []
  layer.add(
    new Konva.Rect({
      x: 0,
      y: 0,
      width: canvas.width,
      height: canvas.height,
      fill: '#fafafa',
      stroke: '#dcdfe6',
      listening: false
    })
  )
  // 走廊画在最下面，包房画在最上面
  const order = (t: string) => (t === 'CORRIDOR' ? 0 : t === 'ROOM' ? 2 : 1)
  const sorted = [...elements].sort((a, b) => order(a.type) - order(b.type))
  for (const el of sorted) {
    if (options.hideStaffOnly && el.staffOnly) continue
    const isRoom = el.type === 'ROOM'
    const roomId = el.roomId ? String(el.roomId) : ''
    const fill =
      (isRoom && roomId && options.roomFill?.(roomId)) || ELEMENT_TYPES[el.type]?.fill || '#ffffff'
    const group = new Konva.Group({
      x: el.x,
      y: el.y,
      rotation: el.rotation || 0,
      draggable: !!options.draggable,
      name: 'map-element',
      id: 'el-' + el.id
    })
    const selected = options.selectedId === el.id
    let shape: Konva.Shape
    let w = el.width || 0
    let h = el.height || 0
    if (el.shape === 'POLYGON' && el.points && el.points.length >= 6) {
      shape = new Konva.Line({
        points: el.points,
        closed: true,
        fill,
        stroke: selected ? '#e6a23c' : '#909399',
        strokeWidth: selected ? 3 : 1,
        dash: el.staffOnly ? [6, 4] : undefined
      })
      const xs = el.points.filter((_, i) => i % 2 === 0)
      const ys = el.points.filter((_, i) => i % 2 === 1)
      w = Math.max(...xs)
      h = Math.max(...ys)
    } else {
      shape = new Konva.Rect({
        width: w,
        height: h,
        fill,
        cornerRadius: isRoom ? 6 : 2,
        stroke: selected ? '#e6a23c' : isRoom ? '#606266' : '#c0c4cc',
        strokeWidth: selected ? 3 : 1,
        dash: el.staffOnly ? [6, 4] : undefined,
        shadowBlur: isRoom ? 2 : 0,
        shadowOpacity: 0.2
      })
    }
    group.add(shape)
    const label = el.label || el.roomNo || ELEMENT_TYPES[el.type]?.label || el.type
    const subtitle = isRoom && roomId ? options.roomSubtitle?.(roomId) : undefined
    group.add(
      new Konva.Text({
        x: 0,
        y: subtitle ? h / 2 - 16 : h / 2 - 8,
        width: Math.max(w, 20),
        align: 'center',
        text: label + (el.staffOnly ? '（员工）' : ''),
        fontSize: isRoom ? 15 : 13,
        fontStyle: isRoom ? 'bold' : 'normal',
        fill: '#303133',
        listening: false
      })
    )
    if (subtitle) {
      group.add(
        new Konva.Text({
          x: 0,
          y: h / 2 + 2,
          width: Math.max(w, 20),
          align: 'center',
          text: subtitle,
          fontSize: 12,
          fill: '#303133',
          listening: false
        })
      )
    }
    if (isRoom && roomId && options.roomBlink?.(roomId)) {
      blinkNodes.push(shape)
    }
    if (options.onElementClick) {
      group.on('click tap', () => options.onElementClick!(el))
      group.on('mouseenter', () => {
        const stage = group.getStage()
        if (stage) stage.container().style.cursor = 'pointer'
      })
      group.on('mouseleave', () => {
        const stage = group.getStage()
        if (stage) stage.container().style.cursor = 'default'
      })
    }
    if (options.draggable) {
      group.dragBoundFunc((pos) => {
        // 拖动限制在画布内（stage 有缩放时 pos 是绝对坐标，这里按 layer 缩放换算）
        const scale = layer.getAbsoluteScale().x || 1
        const maxX = (canvas.width - w) * scale
        const maxY = (canvas.height - h) * scale
        return {
          x: Math.min(Math.max(pos.x, 0), Math.max(maxX, 0)),
          y: Math.min(Math.max(pos.y, 0), Math.max(maxY, 0))
        }
      })
      group.on('dragend', () => options.onDragEnd?.(el, Math.round(group.x()), Math.round(group.y())))
    }
    layer.add(group)
  }
  layer.draw()
  return { blinkNodes }
}

/** 让 stage 适配容器宽度（按比例缩放） */
export const fitStage = (stage: Konva.Stage, container: HTMLElement, canvas: { width: number; height: number }) => {
  const width = Math.max(container.clientWidth, 300)
  const scale = Math.min(1, width / canvas.width)
  stage.width(canvas.width * scale)
  stage.height(canvas.height * scale)
  stage.scale({ x: scale, y: scale })
  return scale
}
