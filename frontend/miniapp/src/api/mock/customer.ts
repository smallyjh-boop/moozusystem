/**
 * 顾客端本地模拟数据（后端接口未上线的部分）。金额一律最小货币单位（分）+ 币种。
 * 联调时按 ../customer.ts 里的 TODO 换成真实接口后，删除对应的模拟。
 */
import type { Id } from '../request'

export interface MenuItem {
  productId: string
  category: string
  name: string
  price: number
  currency: string
  soldOut?: boolean
}

export interface ServiceOrder {
  orderNo: string
  status: 'SUBMITTED' | 'ACCEPTED' | 'DELIVERED'
  lines: Array<{ productId: string; name: string; qty: number; amount: number }>
  amount: number
  currency: string
  remark?: string
  createdAt: number
}

export interface WineDeposit {
  depositId: string
  name: string
  remaining: number
  unit: string
  expireDate: string
}

export const menu: MenuItem[] = [
  { productId: 'P1001', category: 'DRINK', name: '青岛啤酒（打）', price: 12000, currency: 'CNY' },
  { productId: 'P1002', category: 'DRINK', name: '可乐', price: 1000, currency: 'CNY' },
  { productId: 'P1003', category: 'DRINK', name: '柠檬茶', price: 2800, currency: 'CNY' },
  { productId: 'P2001', category: 'SNACK', name: '果盘（大）', price: 8800, currency: 'CNY' },
  { productId: 'P2002', category: 'SNACK', name: '爆米花', price: 1800, currency: 'CNY' },
  { productId: 'P2003', category: 'SNACK', name: '鸭脖', price: 3800, currency: 'CNY', soldOut: true },
  { productId: 'P3001', category: 'FOOD', name: '炒饭', price: 3200, currency: 'CNY' }
]

export const orders: ServiceOrder[] = []

export function placeOrder(lines: Array<{ productId: string; qty: number }>, remark: string | undefined, key: string) {
  const exist = orders.find((o) => o.orderNo === key)
  if (exist) return exist
  const ls = lines
    .filter((l) => l.qty > 0)
    .map((l) => {
      const m = menu.find((x) => x.productId === l.productId)!
      return { productId: l.productId, name: m.name, qty: l.qty, amount: m.price * l.qty }
    })
  const order: ServiceOrder = {
    orderNo: key,
    status: 'SUBMITTED',
    lines: ls,
    amount: ls.reduce((s, x) => s + x.amount, 0),
    currency: 'CNY',
    remark,
    createdAt: Date.now()
  }
  orders.unshift(order)
  return order
}

export function call(type: string) {
  return { type, status: 'PENDING', createdAt: Date.now() }
}

export const wines: WineDeposit[] = [
  { depositId: 'W001', name: '芝华士 12 年', remaining: 1, unit: '瓶', expireDate: '2027-03-01' },
  { depositId: 'W002', name: '百威（箱）', remaining: 2, unit: '箱', expireDate: '2027-01-15' }
]

export function retrieveWine(depositId: string, qty: number) {
  return { depositId, qty, status: 'PENDING_STAFF_CONFIRM' }
}

export const member = {
  id: 'demo',
  nickname: '演示会员',
  mobileMasked: '138****0000',
  levelName: '金卡',
  levelCode: 'GOLD',
  visitCount: 12,
  totalSpent: 368000,
  currency: 'CNY',
  demo: true
}

export const assets = {
  storedValue: 120000,
  points: 2860,
  currency: 'CNY',
  timesCards: [
    { id: 'TC1', name: '足疗 60 分钟 10 次卡', remaining: 7, total: 10, expireDate: '2027-06-30' },
    { id: 'TC2', name: '采耳 5 次卡', remaining: 5, total: 5, expireDate: '2027-03-31' }
  ],
  coupons: [
    { id: 'CP1', name: '满 300 减 50', desc: '包房消费满 300 可用', expireDate: '2027-01-31' },
    { id: 'CP2', name: '生日果盘', desc: '生日当月到店赠送', expireDate: '2027-12-31' }
  ]
}

export const bill = {
  sessionId: 'demo',
  billId: 'demo',
  status: 'OPEN',
  currency: 'CNY',
  items: [
    { id: 'i1', itemType: 'ROOM', name: '中包 房费（预估）', quantity: 1, unitPrice: 19800, amount: 19800 },
    { id: 'i2', itemType: 'GOODS', name: '青岛啤酒（打）', quantity: 1, unitPrice: 12000, amount: 12000 },
    { id: 'i3', itemType: 'SERVICE', name: '足疗 60 分钟', quantity: 1, unitPrice: 19800, amount: 19800 }
  ],
  totalAmount: 51600,
  paidAmount: 0,
  demo: true
}

export function pay(billId: Id, amount: number, channel: string, key: string) {
  return { billId, amount, channel, payNo: key, status: 'SUCCESS' }
}

export function demoRoom(roomId: Id) {
  return {
    roomId,
    roomNo: 'V101',
    roomName: 'V101 中包',
    floorId: 'demo-floor',
    floorNo: 1,
    floorName: '1F',
    baseStatus: 'KTV',
    sessionId: undefined,
    demo: true
  }
}

export function demoFloorMap() {
  return {
    audience: 'CUSTOMER',
    floorId: 'demo-floor',
    floorNo: 1,
    floorName: '1F',
    version: 1,
    canvas: { width: 800, height: 500 },
    elements: [
      { id: 'room-V101', type: 'ROOM', x: 40, y: 40, width: 160, height: 120, roomId: 'demo', roomNo: 'V101', roomName: 'V101 中包' },
      { id: 'room-V102', type: 'ROOM', x: 240, y: 40, width: 160, height: 120, roomNo: 'V102', roomName: 'V102' },
      { id: 'room-S101', type: 'ROOM', x: 440, y: 40, width: 160, height: 120, roomNo: 'S101', roomName: 'S101 足疗' },
      { id: 'corridor', type: 'CORRIDOR', x: 40, y: 200, width: 720, height: 80, label: '走廊' },
      { id: 'wc', type: 'RESTROOM', x: 640, y: 40, width: 120, height: 120, label: '洗手间' },
      { id: 'exit', type: 'EXIT', x: 40, y: 320, width: 120, height: 80, label: '出口' },
      { id: 'cashier', type: 'FRONT_DESK', x: 240, y: 320, width: 160, height: 80, label: '前台' }
    ],
    locators: [{ code: 'L1-01', name: '电梯口', x: 400, y: 240, headingDeg: 90 }]
  }
}

export function demoLocator(code: string) {
  const map = demoFloorMap()
  return { locator: { ...map.locators[0], code, floorId: map.floorId }, map }
}
