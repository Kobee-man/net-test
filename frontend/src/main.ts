import { createApp, h } from 'vue'
import { ConfigProvider } from 'ant-design-vue'
import zhCN from 'ant-design-vue/es/locale/zh_CN'
import App from './App.vue'
import './style.css'
import './components.css'
import { mailTheme } from './theme'

createApp({
  render: () => h(ConfigProvider, { locale: zhCN, theme: mailTheme, autoInsertSpaceInButton: false }, () => h(App)),
}).mount('#app')
