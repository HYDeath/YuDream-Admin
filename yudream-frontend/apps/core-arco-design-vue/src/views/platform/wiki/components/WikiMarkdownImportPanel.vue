<script setup lang="ts">
import type { WikiMarkdownImportReport } from '@/api/modules/platform-wiki'
import { computed, inject, ref } from 'vue'
import { importWikiMarkdown, importWikiMarkdownArchive } from '@/api/modules/platform-wiki'
import { wikiWorkbenchKey } from '../wiki-utils'

/**
 * 批量导入 Markdown 目录：旧 VuePress 站点迁移的入口。
 *
 * 两种来源：
 * - zip 包（推荐）：.md 与图片一起打包上传，图片作为附件导入，正文里的相对图片路径会被改写成新地址；
 * - 选择本地目录：浏览器只能读文本，图片会按 data URL 内联提交，包体明显变大，因此只作为轻量补充。
 *
 * 必须先「预演」再「执行」：预演只解析不写库，把将建的目录/页面数、标题回退项、
 * 无法转换的语法一次列清；执行按钮在预演之前不可用，避免「导进去了但不知道导了什么」。
 */
const store = inject(wikiWorkbenchKey)!
const toast = useYdToast()
const picker = useYdFilePicker()

/** 目标父目录：默认知识库根，可选已有目录节点 */
const parentOptions = computed(() => {
  const options: { label: string, value: string }[] = [{ label: '知识库根目录', value: '0' }]
  const walk = (nodes: typeof store.tree.value, depth: number) => {
    for (const node of nodes) {
      if (node.nodeType === 'DIRECTORY') {
        options.push({ label: `${'— '.repeat(depth)}${node.title}`, value: node.id })
        walk(node.children || [], depth + 1)
      }
    }
  }
  walk(store.tree.value, 0)
  return options
})
const parentId = ref('0')
const publishAfterImport = ref(false)
const importAttachments = ref(true)
const encoding = ref('')

const archive = ref<File | null>(null)
const folderFiles = ref<{ path: string, content: string }[]>([])
const folderName = ref('')

const previewing = ref(false)
const importing = ref(false)
const report = ref<WikiMarkdownImportReport | null>(null)
const failure = ref('')

const hasSource = computed(() => Boolean(archive.value) || folderFiles.value.length > 0)
const sourceLabel = computed(() => {
  if (archive.value) {
    return `${archive.value.name}（${formatBytes(archive.value.size)}）`
  }
  if (folderFiles.value.length) {
    return `${folderName.value || '所选目录'}（${folderFiles.value.length} 个文件）`
  }
  return ''
})

function formatBytes(size: number) {
  if (size < 1024) {
    return `${size} B`
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(1)} KB`
  }
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

async function chooseArchive() {
  const [file] = await picker.open({ accept: '.zip,application/zip', multiple: false })
  if (!file) {
    return
  }
  if (!/\.zip$/i.test(file.name)) {
    toast.warning('请上传 .zip 包（把 .md 目录直接压缩即可）')
    return
  }
  archive.value = file
  folderFiles.value = []
  folderName.value = ''
  resetReport()
}

async function chooseFolder() {
  const picked = await picker.open({ multiple: true, directory: true })
  if (!picked.length) {
    return
  }
  const files: { path: string, content: string }[] = []
  for (const file of picked) {
    // webkitRelativePath = 顶层目录/子路径；导入时以顶层目录为根，避免凭空多一级
    const relative = (file.webkitRelativePath || file.name).split('/').slice(file.webkitRelativePath ? 1 : 0).join('/')
    const lower = relative.toLowerCase()
    if (lower.endsWith('.md') || lower.endsWith('.markdown')) {
      files.push({ path: relative, content: await file.text() })
    }
    else if (/\.(?:png|jpe?g|gif|webp|bmp|avif|ico|svg)$/i.test(lower)) {
      // 目录选择无法上传二进制：图片按 data URL 一并提交，由后端解码后作为附件落库
      files.push({ path: relative, content: await toDataUrl(file) })
    }
  }
  if (!files.length) {
    toast.warning('所选目录里没有 .md 文件')
    return
  }
  folderFiles.value = files
  folderName.value = picked[0]!.webkitRelativePath.split('/')[0] || ''
  archive.value = null
  resetReport()
}

function toDataUrl(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result || ''))
    reader.onerror = () => reject(new Error(`读取图片失败：${file.name}`))
    reader.readAsDataURL(file)
  })
}

function resetReport() {
  report.value = null
  failure.value = ''
}

function options(dryRun: boolean) {
  return {
    parentId: parentId.value,
    dryRun,
    publish: publishAfterImport.value,
    importAttachments: importAttachments.value,
    encoding: encoding.value.trim(),
  }
}

async function run(dryRun: boolean) {
  if (!store.spaceId.value || !hasSource.value) {
    return
  }
  failure.value = ''
  if (dryRun) {
    previewing.value = true
  }
  else {
    importing.value = true
  }
  try {
    const response = archive.value
      ? await importWikiMarkdownArchive(store.spaceId.value, archive.value, options(dryRun))
      : await importWikiMarkdown(store.spaceId.value, folderFiles.value, options(dryRun))
    report.value = response.data
    if (dryRun) {
      toast.success('预演完成', { description: `将创建 ${response.data.directoryCount} 个目录、${response.data.pageCount} 个页面` })
    }
    else {
      toast.success('导入完成', { description: `${response.data.pageCount} 个页面已入库，${response.data.unpublishedCount} 个未发布` })
      // 目录树是批量写入的，重拉一次才能看到新节点
      await store.reloadTree()
    }
  }
  catch (error) {
    failure.value = error instanceof Error ? error.message : '导入失败'
  }
  finally {
    previewing.value = false
    importing.value = false
  }
}

const failedPublish = computed(() => report.value?.publishFailures ?? [])
const warnings = computed(() => report.value?.warnings ?? [])
const skipped = computed(() => report.value?.skippedFiles ?? [])
const unconverted = computed(() => report.value?.unconverted ?? [])
const importedAttachments = computed(() => report.value?.attachments.filter(item => item.imported) ?? [])

const pageRows = computed(() => (report.value?.pages ?? []).slice(0, 200).map((page, index) => ({ ...page, key: `${index}:${page.sourcePath}` })))
</script>

<template>
  <div class="mk-import">
    <YdScrollArea class="mk-import__scroll">
      <div class="mk-import__inner">
        <YdCard class="mk-import__head">
          <div class="mk-import__title">
            <div>
              <strong>批量导入 Markdown 目录</strong>
              <p>把旧 VuePress 站点的 .md 目录搬进来：按路径建目录、按原文建页面，导入后可在作者编辑区继续改。</p>
            </div>
            <YdButton variant="outline" size="sm" @click="parentId = '0'">
              <YdIcon name="morph:rotate-ccw" /> 回到根目录
            </YdButton>
          </div>

          <div class="mk-import__options">
            <label class="mk-import__field">
              <span><YdIcon name="morph:folder-tree" /> 导入到</span>
              <YdSelect v-model="parentId" :options="parentOptions" aria-label="导入到哪个目录" />
            </label>
            <label class="mk-import__field mk-import__field--narrow">
              <span><YdIcon name="morph:file-type" /> 编码</span>
              <YdInput v-model="encoding" placeholder="UTF-8（旧站点为 GBK 时填 GBK）" aria-label="文本编码" />
            </label>
            <label class="mk-import__toggle">
              <YdSwitch v-model="importAttachments" />
              <span>导入图片等附件</span>
            </label>
            <label class="mk-import__toggle">
              <YdSwitch v-model="publishAfterImport" />
              <span>导入后直接发布</span>
            </label>
          </div>

          <div class="mk-import__sources">
            <div class="mk-import__field">
              <span><YdIcon name="morph:file-archive" /> 上传 zip（推荐）</span>
              <YdButton variant="outline" :loading="previewing || importing" @click="chooseArchive">
                <YdIcon name="morph:upload" /> 选择 .zip 包
              </YdButton>
            </div>
            <div class="mk-import__field">
              <span><YdIcon name="morph:folder-open" /> 选择本地目录</span>
              <YdButton variant="outline" :disabled="Boolean(archive)" @click="chooseFolder">
                <YdIcon name="morph:folder-open" /> 选择目录
              </YdButton>
            </div>
          </div>

          <p v-if="hasSource" class="mk-import__source-line">
            <YdIcon name="morph:circle-check" /> {{ sourceLabel }}
          </p>
          <p v-if="publishAfterImport" class="mk-import__hint">
            <YdIcon name="morph:info" /> 发布是同步建检索索引的：单批超过 100 页会自动降级为「只存草稿」，请在页面树里分批发布。
          </p>
          <p v-if="folderFiles.length" class="mk-import__hint">
            <YdIcon name="morph:info" /> 目录选择模式下图片以 data URL 提交，包体较大；图片多的站点请改用 zip。
          </p>

          <div class="mk-import__actions">
            <YdButton variant="outline" :loading="previewing" :disabled="!hasSource || importing" @click="run(true)">
              <YdIcon name="morph:scan-eye" /> 预演
            </YdButton>
            <YdButton :loading="importing" :disabled="!hasSource || !report?.dryRun || previewing" @click="run(false)">
              <YdIcon name="morph:download-cloud" /> 执行导入
            </YdButton>
            <span v-if="!report?.dryRun" class="mk-import__gate">先预演确认结果，再执行导入</span>
          </div>

          <YdAlert v-if="failure" variant="destructive" title="导入失败" :description="failure" />
        </YdCard>

        <template v-if="report">
          <YdCard class="mk-import__report">
            <div class="mk-import__report-head">
              <strong>{{ report.dryRun ? '预演结果' : '导入结果' }}</strong>
              <span v-if="!report.dryRun" class="mk-import__report-tag">
                {{ report.published ? '已发布' : '仅草稿' }} · 空间 {{ report.spaceSlug }}
              </span>
              <span v-else class="mk-import__report-tag">未写库</span>
            </div>
            <div class="mk-import__stats">
              <YdStat label="目录" :value="report.directoryCount" />
              <YdStat label="页面" :value="report.pageCount" />
              <YdStat label="附件" :value="report.attachmentCount" />
              <YdStat label="标题回退" :value="report.titleFallbackCount" />
              <YdStat label="未发布" :value="report.unpublishedCount" />
            </div>
            <p v-if="report.titleFallbackCount" class="mk-import__hint">
              <YdIcon name="morph:info" /> {{ report.titleFallbackCount }} 个页面缺少标题，已回退使用文件名或首个一级标题，导入后可在编辑区改标题。
            </p>
          </YdCard>

          <YdCard v-if="warnings.length || skipped.length || failedPublish.length">
            <div class="mk-import__section">
              <strong>需要处理</strong>
              <ul v-if="failedPublish.length" class="mk-import__list mk-import__list--danger">
                <li v-for="item in failedPublish" :key="item">发布失败 · {{ item }}</li>
              </ul>
              <ul v-if="warnings.length" class="mk-import__list">
                <li v-for="item in warnings" :key="item">{{ item }}</li>
              </ul>
              <ul v-if="skipped.length" class="mk-import__list">
                <li v-for="item in skipped" :key="item">未导入 · {{ item }}</li>
              </ul>
            </div>
          </YdCard>

          <YdCard v-if="unconverted.length">
            <div class="mk-import__section">
              <strong>无法转换的语法（按原文保留）</strong>
              <p class="mk-import__hint">这些写法宿主渲染器不认识，导入后会被当作普通文本显示，需要手工改写。</p>
              <ul class="mk-import__list">
                <li v-for="item in unconverted" :key="item">{{ item }}</li>
              </ul>
            </div>
          </YdCard>

          <YdCard v-if="importedAttachments.length">
            <div class="mk-import__section">
              <strong>附件（{{ importedAttachments.length }}）</strong>
              <ul class="mk-import__list">
                <li v-for="item in importedAttachments.slice(0, 50)" :key="item.sourcePath">
                  {{ item.sourcePath }} → {{ item.url }}
                </li>
              </ul>
            </div>
          </YdCard>

          <YdCard>
            <div class="mk-import__section">
              <strong>页面（{{ report.pageCount }}）</strong>
              <p v-if="report.pageCount > pageRows.length" class="mk-import__hint">
                仅显示前 {{ pageRows.length }} 条，其余已导入。
              </p>
              <YdResponsiveEnhancedTable
                row-key="key"
                stripe
                :columns="[
                  { accessorKey: 'title', header: '标题', minWidth: 220 },
                  { id: 'path', header: '知识库路径', minWidth: 200 },
                  { id: 'titleSource', header: '标题来源', width: 110 },
                  { id: 'status', header: '状态', width: 100 },
                ]"
                :data="pageRows"
              >
                <template #cell-title="{ row }">
                  <div class="mk-import__cell">
                    <strong>{{ row.original.title }}</strong>
                    <span class="mk-import__cell-sub">{{ row.original.sourcePath }}</span>
                  </div>
                </template>
                <template #cell-path="{ row }">
                  <span class="mk-import__cell-sub">{{ row.original.path || '-' }}</span>
                </template>
                <template #cell-titleSource="{ row }">
                  <span v-if="row.original.titleSource === 'frontmatter'">frontmatter</span>
                  <span v-else class="mk-import__fallback">
                    {{ row.original.titleSource === 'heading' ? '一级标题' : '文件名' }}
                  </span>
                </template>
                <template #cell-status="{ row }">
                  <span v-if="report.dryRun" class="mk-import__cell-sub">待导入</span>
                  <span v-else-if="row.original.published">已发布</span>
                  <span v-else class="mk-import__fallback">草稿</span>
                </template>
              </YdResponsiveEnhancedTable>
            </div>
          </YdCard>
        </template>
      </div>
    </YdScrollArea>
  </div>
</template>

<style scoped>
.mk-import {
  display: flex;
  flex-direction: column;
  min-height: 0;
  height: 100%;
}

.mk-import__scroll {
  flex: 1 1 auto;
  min-height: 0;
}

.mk-import__inner {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 2px;
}

.mk-import__title,
.mk-import__report-head {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  justify-content: space-between;
}

.mk-import__title p {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--color-text-3);
}

.mk-import__options,
.mk-import__sources {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 12px;
  align-items: flex-end;
}

.mk-import__field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 220px;
  font-size: 12px;
  color: var(--color-text-3);
}

.mk-import__field--narrow {
  min-width: 180px;
}

.mk-import__field span {
  display: inline-flex;
  gap: 4px;
  align-items: center;
}

.mk-import__toggle {
  display: inline-flex;
  gap: 8px;
  align-items: center;
  font-size: 13px;
}

.mk-import__source-line,
.mk-import__hint {
  display: flex;
  gap: 6px;
  align-items: flex-start;
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--color-text-3);
}

.mk-import__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 14px;
  align-items: center;
}

.mk-import__gate {
  font-size: 12px;
  color: var(--color-text-3);
}

.mk-import__report-tag {
  font-size: 12px;
  color: var(--color-text-3);
}

.mk-import__stats {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-top: 12px;
}

.mk-import__section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mk-import__list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.8;
  color: var(--color-text-2);
  word-break: break-all;
}

.mk-import__list--danger {
  color: rgb(var(--danger-6));
}

.mk-import__cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.mk-import__cell-sub {
  font-size: 12px;
  color: var(--color-text-3);
  word-break: break-all;
}

.mk-import__fallback {
  font-size: 12px;
  color: rgb(var(--warning-6));
}
</style>
