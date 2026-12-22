// 贴纸规格（毫米）。纸张边距为 0，由单元格内边距让开打印机印不到的边缘。
export interface StickerSize {
  key: string
  label: string
  hint: string
  /** 纸张 */
  page: [number, number]
  /** 单张贴纸 */
  cell: [number, number]
  cols: number
  rows: number
  /** 首张贴纸离纸边 [左, 上]、贴纸之间横向间隔 */
  offset: [number, number]
  gapX: number
  /** 需要自己裁开：画裁切线 */
  cut: boolean
}

export const STICKER_SIZES: StickerSize[] = [
  {
    key: 'a4-8',
    label: 'A4 纸，一页 8 张（自己裁开）',
    hint: '普通 A4 纸或整张不干胶，沿虚线裁开；每张 105 × 74 毫米',
    page: [210, 297],
    cell: [105, 74.25],
    cols: 2,
    rows: 4,
    offset: [0, 0],
    gapX: 0,
    cut: true
  },
  {
    key: 'a4-label8',
    label: 'A4 标签纸，一页 8 贴（99.1 × 67.7）',
    hint: '已模切的 A4 标签纸，每贴 99.1 × 67.7 毫米',
    page: [210, 297],
    cell: [99.1, 67.7],
    cols: 2,
    rows: 4,
    offset: [4.65, 13.1],
    gapX: 2.5,
    cut: false
  },
  {
    key: 'a6',
    label: 'A6 一页 1 张（台卡）',
    hint: 'A6 卡纸，适合放桌面台卡；105 × 148 毫米',
    page: [105, 148],
    cell: [105, 148],
    cols: 1,
    rows: 1,
    offset: [0, 0],
    gapX: 0,
    cut: false
  },
  {
    key: 'sq80',
    label: '80 毫米方形标签（标签打印机）',
    hint: '80 × 80 毫米不干胶标签',
    page: [80, 80],
    cell: [80, 80],
    cols: 1,
    rows: 1,
    offset: [0, 0],
    gapX: 0,
    cut: false
  }
]
