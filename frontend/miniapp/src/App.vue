<script setup lang="ts">
import { onLaunch } from '@dcloudio/uni-app'

onLaunch(() => {
  // 入口参数在 pages/index/index 里解析（扫包房码 / 加钟确认码 / 技师入口）
})
</script>

<style>
page {
  background: #f5f4f8;
  color: #1f1b2e;
  font-size: 14px;
}
.container {
  padding: 12px;
}
.card {
  background: #fff;
  border-radius: 10px;
  padding: 12px;
  margin-bottom: 12px;
  box-shadow: 0 1px 3px rgba(59, 42, 99, 0.06);
}
.card-title {
  font-size: 15px;
  font-weight: 600;
  margin-bottom: 8px;
  display: block;
}
.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 0;
}
.muted {
  color: #8a8699;
  font-size: 12px;
}
.btn {
  background: #6b4fbb;
  color: #fff;
  border-radius: 8px;
  font-size: 14px;
  line-height: 40px;
  text-align: center;
  margin: 8px 0;
}
.btn-ghost {
  background: #fff;
  color: #6b4fbb;
  border: 1px solid #6b4fbb;
}
.btn-danger {
  background: #e5484d;
}
.btn-small {
  display: inline-block;
  line-height: 28px;
  padding: 0 12px;
  font-size: 12px;
  margin: 0 0 0 6px;
}
.btn-disabled {
  opacity: 0.45;
}
.tag {
  display: inline-block;
  font-size: 11px;
  padding: 0 6px;
  line-height: 18px;
  border-radius: 9px;
  background: #ece8f7;
  color: #6b4fbb;
}
.demo-banner {
  background: #fff7e0;
  color: #946200;
  font-size: 12px;
  padding: 6px 10px;
  border-radius: 6px;
  margin-bottom: 10px;
}
.input {
  background: #fff;
  border: 1px solid #dcd8e8;
  border-radius: 8px;
  height: 40px;
  padding: 0 10px;
  margin: 6px 0;
}
.tabs {
  display: flex;
  background: #fff;
  border-radius: 10px;
  margin-bottom: 12px;
  overflow: hidden;
}
.tab {
  flex: 1;
  text-align: center;
  line-height: 40px;
  color: #6b6780;
}
.tab.active {
  color: #6b4fbb;
  font-weight: 600;
  border-bottom: 2px solid #6b4fbb;
}
.grid {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}
.tile {
  width: calc(50% - 5px);
  box-sizing: border-box;
  background: #fff;
  border-radius: 10px;
  padding: 18px 12px;
  text-align: center;
}
.tile-icon {
  font-size: 26px;
  display: block;
}
.tile-text {
  font-size: 14px;
  margin-top: 6px;
  display: block;
}
.error {
  color: #e5484d;
  font-size: 13px;
  padding: 8px 0;
}
</style>
