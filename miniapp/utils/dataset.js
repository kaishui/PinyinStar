// 数据集索引：把 data/pinyin.js 组织成便于页面查询的索引结构

const raw = require('../data/pinyin.js');
const audioKeys = require('../data/audio_keys.js');

function indexById(list) {
  const map = {};
  for (let i = 0; i < list.length; i++) map[list[i].id] = list[i];
  return map;
}

const phonemes = raw.phonemes;
const syllables = raw.syllables;
const hanzi = raw.hanzi;
const words = raw.words;
const lessons = raw.lessons;
const lessonItems = raw.lessonItems;

const phonemeById = indexById(phonemes);
const syllableById = indexById(syllables);
const hanziById = indexById(hanzi);
const wordById = indexById(words);

const lessonById = indexById(lessons);

// 同一无调音节的四声家族（用于四声练习 / 拼读选项）
const syllablesByPlain = {};
for (let i = 0; i < syllables.length; i++) {
  const s = syllables[i];
  if (!syllablesByPlain[s.plain]) syllablesByPlain[s.plain] = {};
  syllablesByPlain[s.plain][s.tone] = s;
}

const itemsByLesson = {};
for (let i = 0; i < lessonItems.length; i++) {
  const it = lessonItems[i];
  if (!itemsByLesson[it.lessonId]) itemsByLesson[it.lessonId] = [];
  itemsByLesson[it.lessonId].push(it);
}
Object.keys(itemsByLesson).forEach((k) => {
  itemsByLesson[k].sort((a, b) => a.order - b.order);
});

const phonemeGroups = {};
for (let i = 0; i < phonemes.length; i++) {
  const p = phonemes[i];
  if (!phonemeGroups[p.groupId]) phonemeGroups[p.groupId] = [];
  phonemeGroups[p.groupId].push(p);
}

function itemsOfLesson(lessonId) {
  return itemsByLesson[lessonId] || [];
}

function itemsByType(type) {
  return lessonItems.filter((it) => it.itemType === type);
}

/** 读取示例汉字对象（syllable.exampleHanziId -> hanzi）。 */
function exampleHanzi(syllable) {
  if (!syllable || !syllable.exampleHanziId) return null;
  return hanziById[syllable.exampleHanziId] || null;
}

const audioKeySet = {};
for (let i = 0; i < audioKeys.length; i++) audioKeySet[audioKeys[i]] = true;

function hasAudio(key) {
  return !!key && !!audioKeySet[key];
}

module.exports = {
  raw,
  audioKeys,
  phonemes,
  syllables,
  hanzi,
  words,
  lessons,
  lessonItems,
  phonemeById,
  syllableById,
  hanziById,
  wordById,
  lessonById,
  syllablesByPlain,
  itemsByLesson,
  phonemeGroups,
  itemsOfLesson,
  itemsByType,
  exampleHanzi,
  hasAudio,
};
