import type { ThemeConfig } from 'ant-design-vue/es/config-provider/context'

// Keep the component library aligned with the existing quiet, warm palette.
export const mailTheme: ThemeConfig = {
  token: {
    colorPrimary: '#34483b',
    colorInfo: '#34483b',
    colorSuccess: '#52745a',
    colorWarning: '#a07d43',
    colorError: '#a74a3b',
    colorText: '#30352f',
    colorTextSecondary: '#596158',
    colorTextPlaceholder: '#6e756c',
    colorBorder: '#dddfd7',
    colorBgLayout: '#f5f5f0',
    colorBgContainer: '#ffffff',
    colorBgContainerDisabled: '#f4f4f0',
    borderRadius: 6,
    controlHeight: 40,
    fontSize: 14,
    fontFamily: "'Microsoft YaHei', 'PingFang SC', 'Noto Sans SC', sans-serif",
    boxShadow: '0 8px 24px rgba(0, 0, 0, 0.06)',
  },
}
