import assert from 'node:assert/strict';
import { test } from 'node:test';
import { openEnums, optionalMembers, scopedDocument } from './api-scope.mjs';

const ref = (name) => ({ $ref: '#/components/schemas/' + name });
const source = {
  paths: {
    '/posts/{id}': {
      parameters: [{ $ref: '#/components/parameters/Id' }],
      get: { operationId: 'read', responses: { 200: { content: { 'application/json': { schema: ref('Post') } } } } },
      delete: { operationId: 'remove' },
    },
    '/other': { post: { operationId: 'create' } },
  },
  components: {
    parameters: { Id: { schema: ref('Identifier') } },
    securitySchemes: { oauth2: { type: 'oauth2' } },
    schemas: {
      Identifier: { type: 'string' },
      Post: { properties: { parent: ref('Post') }, discriminator: { mapping: { media: ref('Media').$ref } } },
      Media: { type: 'object' },
      Unused: { type: 'boolean' },
    },
  },
};

test('the mobile API keeps path parameters, recursive schemas, discriminator mappings and security schemes', () => {
  const { paths, components } = scopedDocument(source, ['read']);
  const { parameters, get } = source.paths['/posts/{id}'];
  assert.deepEqual(paths, { '/posts/{id}': { parameters, get } });
  assert.deepEqual(components.parameters, source.components.parameters);
  assert.deepEqual(components.securitySchemes, source.components.securitySchemes);
  assert.deepEqual(Object.keys(components.schemas), ['Identifier', 'Post', 'Media']);
});

test('a removed operation or missing component fails generation', () => {
  assert.throws(() => scopedDocument(source, ['renamed']), /renamed/);
  const broken = structuredClone(source);
  delete broken.components.schemas.Media;
  assert.throws(() => scopedDocument(broken, ['read']), /Media/);
});

test('an open enum has the value that one the app does not know is read as, and nothing else changes', () => {
  const schema = { properties: { kind: { type: 'string', enum: ['a'] }, enum: { type: 'string' }, list: [1, null] } };
  const opened = structuredClone(schema);
  opened.properties.kind.enum.push('UNRECOGNIZED');
  assert.deepEqual(openEnums(schema), opened);
  assert.deepEqual(schema.properties.kind.enum, ['a']);
});

test('a member that earlier servers leave out is optional, and one that is not required fails', () => {
  const document = { components: { schemas: { Post: { required: ['id', 'new'] }, Media: { type: 'object' } } } };
  const { schemas } = optionalMembers(document, { Post: ['new'] }).components;
  assert.deepEqual(schemas, { Post: { required: ['id'] }, Media: { type: 'object' } });
  assert.throws(() => optionalMembers(document, { Post: ['old'] }), /Post: old/);
  assert.deepEqual(document.components.schemas.Post.required, ['id', 'new']);
});
