import { defineConfig } from 'vitepress'
import { generateSidebar } from 'vitepress-sidebar'

export default defineConfig({
  title: 'Dawn AI',
  description: 'Dawn AI 设计与技术文档',
  lang: 'zh-CN',
  base: '/dawn-ai/',
  cleanUrls: true,
  lastUpdated: true,
  srcExclude: ['**/node_modules/**'],
  rewrites: { 'overview.md': 'index.md' },
  ignoreDeadLinks: [/^https?:\/\/localhost/],
  themeConfig: {
    search: { provider: 'local' },
    outline: { level: [2, 3], label: '本页目录' },
    socialLinks: [{ icon: 'github', link: 'https://github.com/Supremes/dawn-ai' }],
    sidebar: generateSidebar({
      documentRootPath: '.',
      useTitleFromFileHeading: true,
      useFolderTitleFromIndexFile: false,
      collapsed: true,
      excludeByGlobPattern: ['overview.md', 'node_modules/**'],
    }),
  },
})
