<script setup lang="ts">
import { computed } from 'vue'
import { linkParts } from './mailLinks'
const props = defineProps<{ body: string }>()
const parts = computed(() => linkParts(props.body))
</script>
<template>
  <div class="mail-body-text"><template v-for="(part, index) in parts" :key="index"><a v-if="part.href" :href="part.href" :title="part.href" target="_blank" rel="noopener noreferrer" referrerpolicy="no-referrer">{{ part.text }}</a><span v-else>{{ part.text }}</span></template></div>
</template>
<style scoped>
.mail-body-text { white-space: pre-wrap; overflow-wrap: anywhere }
a { color: #3f6753; text-decoration: underline; text-underline-offset: 3px }
a:hover { color: #254330 }
</style>
